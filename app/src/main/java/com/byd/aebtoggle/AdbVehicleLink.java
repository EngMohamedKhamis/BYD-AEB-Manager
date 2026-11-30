package com.byd.aebtoggle;

import android.os.SystemClock;

import com.byd.aebtoggle.core.Aeb;
import com.byd.aebtoggle.core.EventLog;
import com.byd.aebtoggle.core.LinkStatus;
import com.byd.aebtoggle.core.ReadResult;
import com.byd.aebtoggle.core.VehicleLink;
import com.byd.aebtoggle.core.WriteResult;

/**
 * The engine's door to the car: a thin adapter over the AdbHelper calls.
 * Exceptions are NOT caught here on purpose: they reach the engine's safety nets.
 */
final class AdbVehicleLink implements VehicleLink {

    /** Reads slower than this get their duration in the log line (faster ones fold into one line). */
    private static final long SLOW_READ_MS = 1500;
    private static final int REPLY_CHARS = 120;
    private static final int READ_REPLY_CHARS = 200;

    @Override
    public ReadResult read() {
        long t0 = SystemClock.elapsedRealtime();
        AdbHelper.VehicleRead vr = AdbHelper.readVehicle();
        long ms = SystemClock.elapsedRealtime() - t0;
        ReadResult r = vr.result;
        String text;
        if (r.aeb == Aeb.OFF) {
            text = "read: AEB OFF";
        } else if (r.aeb == Aeb.ON) {
            text = "read: AEB ON";
        } else {
            text = r.link == LinkStatus.SUCCESS ? "read: reply not understood" : "read failed: " + r.link;
        }
        StateStore.event(ms >= SLOW_READ_MS ? text + " (slow: " + ms + " ms)" : text);
        if (r.link == LinkStatus.SUCCESS) noteReadReply(vr.rawOutput);
        return r;
    }

    private static volatile boolean readReplyShown = false;

    /** Logs the full combined read shape once per process. */
    private static void noteReadReply(String raw) {
        if (readReplyShown) return;
        readReplyShown = true;
        StateStore.event("read reply: " + EventLog.oneLine(raw, READ_REPLY_CHARS));
    }

    /** Turns AEB OFF. There is deliberately no method here that turns it on. */
    @Override
    public WriteResult writeDisable() {
        long t0 = SystemClock.elapsedRealtime();
        AdbHelper.AdbResponse res = AdbHelper.setAebState(false);
        long ms = SystemClock.elapsedRealtime() - t0;
        StateStore.event("write AEB off: " + res.status + " in " + ms + " ms; reply: "
                + EventLog.oneLine(res.output, REPLY_CHARS));
        return WriteResult.of(res.status);
    }
}
