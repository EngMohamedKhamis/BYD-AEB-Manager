package com.byd.aebtoggle;

import com.byd.aebtoggle.core.Aeb;
import com.byd.aebtoggle.core.AdbShell;
import com.byd.aebtoggle.core.AutoStartUiParser;
import com.byd.aebtoggle.core.EventLog;
import com.byd.aebtoggle.core.LinkStatus;
import com.byd.aebtoggle.core.ParcelParser;
import com.byd.aebtoggle.core.PowerLevel;
import com.byd.aebtoggle.core.ProvisioningReport;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class AdbHelper {

    public enum AdbStatus { SUCCESS, AUTH_FAIL, TIMEOUT, CLOSED, ERROR }
    public static class AdbResponse {
        public AdbStatus status;
        public String output;
        public AdbResponse(AdbStatus s, String o) { this.status = s; this.output = o; }
    }

    private static final String AUTOSTART_COMPONENT =
            "com.byd.appstartmanagement/com.byd.appstartmanagement.frame.AppStartManagement";
    private static final String AUTOSTART_DUMP_CMD =
            "rm -f /data/local/tmp/aeb_ui.xml; "
            + "(uiautomator dump --compressed /data/local/tmp/aeb_ui.xml >/dev/null 2>&1 "
            + "|| uiautomator dump /data/local/tmp/aeb_ui.xml >/dev/null 2>&1); "
            + "if [ -s /data/local/tmp/aeb_ui.xml ]; then "
            + "tr '>' '\\n' < /data/local/tmp/aeb_ui.xml | grep 'package=\"com.byd.appstartmanagement\"'; "
            + "else echo UI_DUMP_FAILED; fi; "
            + "rm -f /data/local/tmp/aeb_ui.xml";

    private static final int MAX_AUTOSTART_SCROLLS = 30;
    private static final int MAX_AUTOSTART_NOT_VISIBLE = 4;

    private static final class Step {
        final ProvisioningReport.Capability cap;
        final String cmd;
        Step(ProvisioningReport.Capability cap, String cmd) {
            this.cap = cap;
            this.cmd = cmd;
        }
    }

    /** Silent HUD toggle path (MainActivity cbFloating): skips BYD AppStartManagement dialog automation. */
    public static boolean grantSelfPermissions() {
        return grantSelfPermissions(new ProvisioningReport(), false);
    }

    /** Full "Grant Permission" button path: sets ops, runs 6 read-back checks, and automates BYD auto-start. */
    public static boolean grantSelfPermissions(ProvisioningReport report) {
        return grantSelfPermissions(report, true);
    }

    private static boolean grantSelfPermissions(ProvisioningReport report, boolean automateAutoStart) {
        String pkg = BuildConfig.APPLICATION_ID;
        Step[] setSteps = {
            new Step(ProvisioningReport.Capability.OVERLAY, "appops set " + pkg + " SYSTEM_ALERT_WINDOW allow"),
            new Step(ProvisioningReport.Capability.OVERLAY, "appops set " + pkg + " android:system_alert_window allow"),
            new Step(ProvisioningReport.Capability.BACKGROUND, "appops set " + pkg + " RUN_IN_BACKGROUND allow"),
            new Step(ProvisioningReport.Capability.BACKGROUND, "appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow"),
            new Step(ProvisioningReport.Capability.BACKGROUND, "appops set " + pkg + " START_FOREGROUND allow"),
            new Step(ProvisioningReport.Capability.DOZE, "dumpsys deviceidle whitelist +" + pkg),
            new Step(ProvisioningReport.Capability.STANDBY, "am set-standby-bucket " + pkg + " active")
        };
        boolean adbAuthorized = false;
        for (int i = 0; i < setSteps.length; i++) {
            AdbResponse res = executeRemoteShellWithResult(setSteps[i].cmd, i == 0);
            report.record(setSteps[i].cap, toLink(res.status));
            if (res.status == AdbStatus.SUCCESS) {
                adbAuthorized = true;
            } else if (res.status == AdbStatus.AUTH_FAIL) {
                return false;
            } else if (i == 0 && res.status != AdbStatus.SUCCESS) {
                return false;
            }
        }

        if (!adbAuthorized) {
            return false;
        }

        // Verify all 4 core permission capabilities via 6 individual read-back checks
        Step[] verifySteps = {
            new Step(ProvisioningReport.Capability.OVERLAY, "appops get " + pkg + " SYSTEM_ALERT_WINDOW"),
            new Step(ProvisioningReport.Capability.BACKGROUND, "appops get " + pkg + " RUN_IN_BACKGROUND"),
            new Step(ProvisioningReport.Capability.BACKGROUND, "appops get " + pkg + " RUN_ANY_IN_BACKGROUND"),
            new Step(ProvisioningReport.Capability.BACKGROUND, "appops get " + pkg + " START_FOREGROUND"),
            new Step(ProvisioningReport.Capability.DOZE, "dumpsys deviceidle whitelist"),
            new Step(ProvisioningReport.Capability.STANDBY, "am get-standby-bucket " + pkg)
        };
        for (int i = 0; i < verifySteps.length; i++) {
            Step s = verifySteps[i];
            AdbResponse res = executeRemoteShellWithResult(s.cmd);
            if (res.status != AdbStatus.SUCCESS) {
                report.record(s.cap, toLink(res.status));
                if (res.status == AdbStatus.AUTH_FAIL) return false;
                continue;
            }
            boolean ok;
            if (s.cap == ProvisioningReport.Capability.DOZE) {
                ok = ProvisioningReport.isDeviceIdleWhitelisted(res.output, pkg);
            } else if (s.cap == ProvisioningReport.Capability.STANDBY) {
                ok = ProvisioningReport.isStandbyBucketActive(res.output);
            } else {
                ok = ProvisioningReport.isAppOpAllowed(res.output);
            }
            if (ok) {
                report.record(s.cap, LinkStatus.SUCCESS);
            } else {
                report.recordFailed(s.cap, "read-back mismatch");
            }
        }
        StateStore.event("grant read-back check finished");

        if (automateAutoStart) {
            configureBydAutoStart(report);
        }

        return adbAuthorized;
    }

    private static void configureBydAutoStart(ProvisioningReport report) {
        AdbResponse startRes = executeRemoteShellWithResult("am start -n " + AUTOSTART_COMPONENT);
        if (startRes.status != AdbStatus.SUCCESS) {
            report.record(ProvisioningReport.Capability.AUTO_START, toLink(startRes.status));
            return;
        }
        sleepQuietly(450);

        int notVisibleRetries = 0;
        int scrollAttempts = 0;
        String lastSignature = "";
        for (int step = 0; step < MAX_AUTOSTART_SCROLLS + MAX_AUTOSTART_NOT_VISIBLE + 2; step++) {
            AdbResponse dumpRes = executeRemoteShellWithResult(AUTOSTART_DUMP_CMD);
            if (dumpRes.status != AdbStatus.SUCCESS) {
                report.record(ProvisioningReport.Capability.AUTO_START, toLink(dumpRes.status));
                return;
            }
            AutoStartUiParser.Decision d = AutoStartUiParser.evaluate(dumpRes.output, BuildConfig.APP_DISPLAY_NAME);
            if (d.action == AutoStartUiParser.Action.NOT_VISIBLE && notVisibleRetries < MAX_AUTOSTART_NOT_VISIBLE) {
                notVisibleRetries++;
                sleepQuietly(400);
                continue;
            }
            if (d.action == AutoStartUiParser.Action.ALREADY_ALLOWED) {
                executeRemoteShellWithResult("input keyevent 4");
                report.record(ProvisioningReport.Capability.AUTO_START, LinkStatus.SUCCESS);
                StateStore.event("auto-start: verified OFF (allowed) after " + scrollAttempts + " scroll(s)");
                return;
            }
            if (d.action == AutoStartUiParser.Action.NEEDS_TAP) {
                AdbResponse tapRes = executeRemoteShellWithResult("input tap " + d.tapX + " " + d.tapY);
                if (tapRes.status != AdbStatus.SUCCESS) {
                    report.leftUntouched(ProvisioningReport.Capability.AUTO_START, "tap failed - check switch manually");
                    StateStore.event("auto-start: tap transport " + tapRes.status + ", left popup open");
                    return;
                }
                sleepQuietly(350);
                AdbResponse verifyRes = executeRemoteShellWithResult(AUTOSTART_DUMP_CMD);
                if (verifyRes.status == AdbStatus.SUCCESS
                        && AutoStartUiParser.evaluate(verifyRes.output, BuildConfig.APP_DISPLAY_NAME).action
                        == AutoStartUiParser.Action.ALREADY_ALLOWED) {
                    executeRemoteShellWithResult("input keyevent 4");
                    report.record(ProvisioningReport.Capability.AUTO_START, LinkStatus.SUCCESS);
                    StateStore.event("auto-start: switched OFF and verified after " + scrollAttempts + " scroll(s)");
                } else {
                    report.leftUntouched(ProvisioningReport.Capability.AUTO_START, "tap unconfirmed - check switch manually");
                    StateStore.event("auto-start: tap unconfirmed, left popup open");
                }
                return;
            }
            if (d.action == AutoStartUiParser.Action.STATE_UNREADABLE) {
                report.leftUntouched(ProvisioningReport.Capability.AUTO_START, "switch unreadable - check manually");
                StateStore.event("auto-start: switch state unreadable, left popup open");
                return;
            }
            if (d.action == AutoStartUiParser.Action.NEED_SCROLL) {
                if (d.visibleSignature.equals(lastSignature)) {
                    report.leftUntouched(ProvisioningReport.Capability.AUTO_START, "app not found - check manually");
                    StateStore.event("auto-start: reached end of list after " + scrollAttempts + " scroll(s), left popup open");
                    return;
                }
                if (scrollAttempts >= MAX_AUTOSTART_SCROLLS) {
                    report.leftUntouched(ProvisioningReport.Capability.AUTO_START, "app not found - check manually");
                    StateStore.event("auto-start: scroll limit (" + MAX_AUTOSTART_SCROLLS + ") reached, left popup open");
                    return;
                }
                lastSignature = d.visibleSignature;
                scrollAttempts++;
                AdbResponse swipeRes = executeRemoteShellWithResult(
                        "input swipe " + d.swipeX + " " + d.swipeStartY + " " + d.swipeX + " " + d.swipeEndY + " 400");
                if (swipeRes.status != AdbStatus.SUCCESS) {
                    report.leftUntouched(ProvisioningReport.Capability.AUTO_START, "scroll failed - check manually");
                    return;
                }
                sleepQuietly(350);
                continue;
            }
            report.leftUntouched(ProvisioningReport.Capability.AUTO_START, "check switch manually");
            StateStore.event("auto-start: " + d.action + ", left popup open");
            return;
        }
        report.leftUntouched(ProvisioningReport.Capability.AUTO_START, "check switch manually");
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static LinkStatus toLink(AdbStatus s) {
        return s == null ? LinkStatus.ERROR : LinkStatus.valueOf(s.name());
    }

    public static AdbResponse getAebState() {
        lastPowerLevel = PowerLevel.UNKNOWN;
        String cmd = "service call autoservice 5 i32 1001 i32 315621418; echo ---AEB---; service call autoservice 5 i32 1038 i32 852492332";
        AdbResponse response = executeRemoteShellWithResult(cmd);
        lastReadOutput = response.output; // S4: raw reply, for the event log (AdbVehicleLink)
        if (response.status == AdbStatus.SUCCESS && response.output != null) {
            ParcelParser.CombinedRead parsed = ParcelParser.parseCombinedRead(response.output);
            lastPowerLevel = parsed.power;
            if (parsed.aeb == Aeb.ON)  return new AdbResponse(AdbStatus.SUCCESS, "00000001");
            if (parsed.aeb == Aeb.OFF) return new AdbResponse(AdbStatus.SUCCESS, "00000000");
        }
        return response;
    }

    // === v18.4: Typed verification for 9-state engine ===

    public enum VerificationResult {
        DISABLED_CONFIRMED,   // AEB is OFF
        ENABLED_DETECTED,     // AEB is ON
        TRANSPORT_FAILURE     // ADB error, timeout, or unparseable response
    }

    public static volatile AdbStatus lastRawStatus = AdbStatus.CLOSED;
    public static volatile PowerLevel lastPowerLevel = PowerLevel.UNKNOWN;
    /** S4: raw text of the last read reply (null when the call produced none). */
    public static volatile String lastReadOutput = null;
    /** S4: CNXN banner of the last connection; logged once per process and when it changes. */
    private static volatile String lastBanner = null;

    /**
     * Typed query that wraps getAebState() into a deterministic 3-value result.
     * Used by the Actor loop to make clean state transitions without string parsing.
     */
    public static VerificationResult queryAebStatus() {
        AdbResponse r = getAebState();
        lastRawStatus = r.status;
        if (r.status != AdbStatus.SUCCESS) return VerificationResult.TRANSPORT_FAILURE;
        if ("00000001".equals(r.output)) return VerificationResult.ENABLED_DETECTED;
        if ("00000000".equals(r.output)) return VerificationResult.DISABLED_CONFIRMED;
        return VerificationResult.TRANSPORT_FAILURE;
    }

    public static AdbResponse setAebState(boolean on) {
        int val = on ? 1 : 0;
        // 944767020 = ADAS_AEB_STATE_SET (write-only); 852492332 is read-only ADAS_AEB_STATE (-10011).
        String cmd = "service call autoservice 6 i32 1038 i32 944767020 i32 " + val;
        return executeRemoteShellWithResult(cmd);
    }

    // =========================================================================
    // S4: transport. The protocol itself is core AdbShell (tested without a car); this part owns
    // the socket and the overall deadline of one call.
    // =========================================================================

    /** Longest one call may take (connect + handshake + shell). Offering the key adds its 15 s wait. */
    private static final long CALL_DEADLINE_MS = 8000;

    /** Closes the socket of a call that runs past its deadline (a blocked read then fails at once). */
    private static final ScheduledThreadPoolExecutor WATCHDOG = newWatchdog();

    private static ScheduledThreadPoolExecutor newWatchdog() {
        ScheduledThreadPoolExecutor w = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "AdbWatchdog");
            t.setDaemon(true);
            return t;
        });
        w.setRemoveOnCancelPolicy(true);
        return w;
    }

    /** Serializes local ADB socket calls so background polling never races Grant Permission pairing. */
    private static final Object ADB_CALL_LOCK = new Object();

    private static final AdbShell.Auth AUTH_PAIRING = new AdbShell.Auth() {
        @Override
        public byte[] sign(byte[] token) throws Exception {
            return AdbKeyStore.get().sign(token);
        }

        @Override
        public byte[] publicKeyPayload() {
            return AdbKeyStore.get().getPublicKeyPayload();
        }
    };

    private static final AdbShell.Auth AUTH_SILENT = new AdbShell.Auth() {
        @Override
        public byte[] sign(byte[] token) throws Exception {
            return AdbKeyStore.get().sign(token);
        }

        @Override
        public byte[] publicKeyPayload() {
            return null;
        }
    };

    public static AdbResponse executeRemoteShellWithResult(String command) {
        return executeRemoteShellWithResult(command, false);
    }

    private static AdbResponse executeRemoteShellWithResult(String command, boolean allowPairing) {
        synchronized (ADB_CALL_LOCK) {
            final Socket socket = new Socket();
            final AtomicBoolean expired = new AtomicBoolean(false);
            final Runnable expire = () -> {
                expired.set(true);
                try { socket.close(); } catch (Exception ignored) {}
            };
            final Object lock = new Object();
            @SuppressWarnings("unchecked")
            final ScheduledFuture<?>[] deadline = new ScheduledFuture<?>[]{
                    WATCHDOG.schedule(expire, CALL_DEADLINE_MS, TimeUnit.MILLISECONDS)};
            try {
                socket.connect(new InetSocketAddress("127.0.0.1", 5555), 2000);
                AdbShell.Result r = AdbShell.run(new AdbShell.Channel() {
                    @Override
                    public InputStream in() throws java.io.IOException {
                        return socket.getInputStream();
                    }

                    @Override
                    public OutputStream out() throws java.io.IOException {
                        return socket.getOutputStream();
                    }

                    @Override
                    public void setReadTimeoutMs(int ms) throws java.io.IOException {
                        socket.setSoTimeout(ms);
                    }

                    @Override
                    public void extendDeadlineMs(int ms) {
                        synchronized (lock) {
                            if (deadline[0].cancel(false)) {
                                deadline[0] = WATCHDOG.schedule(expire, ms + CALL_DEADLINE_MS, TimeUnit.MILLISECONDS);
                            }
                        }
                    }
                }, command, allowPairing ? AUTH_PAIRING : AUTH_SILENT);
                noteBanner(r.banner);
                LinkStatus status = (expired.get() && r.status != LinkStatus.SUCCESS) ? LinkStatus.TIMEOUT : r.status;
                return new AdbResponse(AdbStatus.valueOf(status.name()), r.output);
            } catch (java.net.SocketTimeoutException e) {
                return new AdbResponse(AdbStatus.TIMEOUT, null);
            } catch (Exception e) {
                return expired.get() ? new AdbResponse(AdbStatus.TIMEOUT, null) : new AdbResponse(AdbStatus.ERROR, e.getMessage());
            } finally {
                synchronized (lock) {
                    deadline[0].cancel(false);
                }
                try { socket.close(); } catch (Exception e) {}
            }
        }
    }

    /** S4: the car's CNXN banner (model, features) goes to the event log once; it is not checked. */
    private static void noteBanner(String banner) {
        if (banner == null || banner.equals(lastBanner)) return;
        lastBanner = banner;
        StateStore.event("adb connected; shell_v2 " + (AdbShell.hasShellV2(banner) ? "yes" : "no")
                + "; banner: " + EventLog.oneLine(banner, 200));
    }
}
