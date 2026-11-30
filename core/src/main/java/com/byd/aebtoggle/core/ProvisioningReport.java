package com.byd.aebtoggle.core;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * S6 / v2.1: per-capability result of "Grant Permission", backed by read-back verification.
 */
public final class ProvisioningReport {

    public enum Capability {
        OVERLAY("Overlay (HUD)"),
        BACKGROUND("Background running"),
        DOZE("Battery optimisation exemption"),
        STANDBY("App standby bucket"),
        AUTO_START("Auto-start (BYD)");

        public final String label;

        Capability(String label) {
            this.label = label;
        }
    }

    public enum Outcome { NOT_TRIED, DELIVERED, FAILED, LEFT_UNTOUCHED }

    private static final Pattern APPOP_ALLOW_LINE = Pattern.compile(".*:\\s*allow([;\\s].*)?$");

    private final Map<Capability, Outcome> outcome = new EnumMap<Capability, Outcome>(Capability.class);
    private final Map<Capability, String> detail = new EnumMap<Capability, String>(Capability.class);

    public ProvisioningReport() {
        for (Capability c : Capability.values()) outcome.put(c, Outcome.NOT_TRIED);
    }

    /** One command or read-back transport result. First failure / untouched status is kept. */
    public synchronized void record(Capability c, LinkStatus status) {
        Outcome now = outcome.get(c);
        if (now == Outcome.FAILED || now == Outcome.LEFT_UNTOUCHED) return; // the first problem is kept
        if (status == LinkStatus.SUCCESS) {
            outcome.put(c, Outcome.DELIVERED);
        } else {
            outcome.put(c, Outcome.FAILED);
            detail.put(c, String.valueOf(status));
        }
    }

    /** Records an explicit verification failure reason (e.g. "read-back mismatch"). */
    public synchronized void recordFailed(Capability c, String reason) {
        Outcome now = outcome.get(c);
        if (now == Outcome.FAILED || now == Outcome.LEFT_UNTOUCHED) return;
        outcome.put(c, Outcome.FAILED);
        detail.put(c, (reason == null || reason.isEmpty()) ? "FAILED" : reason);
    }

    /** Pure verifier for single-op `appops get <pkg> <op>` output. */
    public static boolean isAppOpAllowed(String out) {
        if (out == null || out.contains("Error:") || out.contains("Exception")) return false;
        boolean hasAllow = false;
        for (String raw : out.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.contains(": ignore") || line.contains(": deny") || line.contains(": errored")) {
                return false;
            }
            if (APPOP_ALLOW_LINE.matcher(line).matches()) {
                hasAllow = true;
            }
        }
        return hasAllow;
    }

    /** Pure verifier for `dumpsys deviceidle whitelist` output against package `pkg`. */
    public static boolean isDeviceIdleWhitelisted(String out, String pkg) {
        if (out == null || pkg == null || pkg.isEmpty()) return false;
        String u = "user," + pkg + ",";
        String s = "system," + pkg + ",";
        String se = "system-excidle," + pkg + ",";
        for (String raw : out.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith(u) || line.startsWith(s) || line.startsWith(se)) {
                return true;
            }
        }
        return false;
    }

    /** Pure verifier for `am get-standby-bucket <pkg>` output (ACTIVE <= 10 on DiLink 5.0). */
    public static boolean isStandbyBucketActive(String out) {
        if (out == null) return false;
        String trimmed = out.trim();
        if (trimmed.isEmpty()) return false;
        if ("active".equalsIgnoreCase(trimmed) || "exempted".equalsIgnoreCase(trimmed)) {
            return true;
        }
        try {
            int bucket = Integer.parseInt(trimmed);
            return bucket >= 1 && bucket <= 10;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** The app chose not to touch this capability (for example an unreadable BYD auto-start switch). */
    public synchronized void leftUntouched(Capability c, String why) {
        outcome.put(c, Outcome.LEFT_UNTOUCHED);
        detail.put(c, why);
    }

    public synchronized Outcome outcome(Capability c) {
        return outcome.get(c);
    }

    public synchronized boolean allDelivered() {
        for (Outcome o : outcome.values()) if (o != Outcome.DELIVERED) return false;
        return true;
    }

    /** One line per capability, in a fixed order, for the dialog and the event log. */
    public synchronized List<String> lines() {
        List<String> out = new ArrayList<String>();
        for (Capability c : Capability.values()) {
            Outcome o = outcome.get(c);
            switch (o) {
                case DELIVERED:
                    out.add("OK   " + c.label);
                    break;
                case FAILED:
                    out.add("FAIL " + c.label + " (" + detail.get(c) + ")");
                    break;
                case LEFT_UNTOUCHED:
                    out.add("SKIP " + c.label + ": " + detail.get(c));
                    break;
                default:
                    out.add("--   " + c.label + ": not tried");
                    break;
            }
        }
        return out;
    }
}
