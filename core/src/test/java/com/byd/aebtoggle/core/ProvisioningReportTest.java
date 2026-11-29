package com.byd.aebtoggle.core;

import java.util.Arrays;

/** S6 / v2.1: the per-capability result of "Grant Permission" and read-back verifiers. */
final class ProvisioningReportTest {
    private ProvisioningReportTest() {
    }

    static void run() {
        T.section("ProvisioningReport: outcomes & recordFailed");
        ProvisioningReport r = new ProvisioningReport();
        T.eq("nothing run: overlay not tried", ProvisioningReport.Outcome.NOT_TRIED, r.outcome(ProvisioningReport.Capability.OVERLAY));
        T.isTrue("nothing run: not all delivered", !r.allDelivered());

        r.record(ProvisioningReport.Capability.OVERLAY, LinkStatus.SUCCESS);
        r.record(ProvisioningReport.Capability.OVERLAY, LinkStatus.TIMEOUT);
        r.record(ProvisioningReport.Capability.OVERLAY, LinkStatus.SUCCESS);
        T.eq("one failed command fails the capability", ProvisioningReport.Outcome.FAILED, r.outcome(ProvisioningReport.Capability.OVERLAY));

        r.record(ProvisioningReport.Capability.BACKGROUND, LinkStatus.SUCCESS);
        r.recordFailed(ProvisioningReport.Capability.BACKGROUND, "read-back mismatch");
        r.record(ProvisioningReport.Capability.BACKGROUND, LinkStatus.SUCCESS);
        T.eq("read-back mismatch overrides prior DELIVERED and sticks",
                ProvisioningReport.Outcome.FAILED, r.outcome(ProvisioningReport.Capability.BACKGROUND));

        r.record(ProvisioningReport.Capability.DOZE, LinkStatus.SUCCESS);
        r.record(ProvisioningReport.Capability.STANDBY, LinkStatus.SUCCESS);
        r.leftUntouched(ProvisioningReport.Capability.AUTO_START, "check switch manually");
        r.record(ProvisioningReport.Capability.AUTO_START, LinkStatus.SUCCESS);
        r.recordFailed(ProvisioningReport.Capability.AUTO_START, "ignored");
        T.eq("left untouched stays untouched", ProvisioningReport.Outcome.LEFT_UNTOUCHED, r.outcome(ProvisioningReport.Capability.AUTO_START));

        T.eq("lines: fixed order, one per capability", Arrays.asList(
                "FAIL Overlay (HUD) (TIMEOUT)",
                "FAIL Background running (read-back mismatch)",
                "OK   Battery optimisation exemption",
                "OK   App standby bucket",
                "SKIP Auto-start (BYD): check switch manually"), r.lines());

        ProvisioningReport fast = new ProvisioningReport();
        fast.record(ProvisioningReport.Capability.OVERLAY, LinkStatus.AUTH_FAIL);
        T.eq("fast fail: the rest is 'not tried'", "--   App standby bucket: not tried", fast.lines().get(3));
        T.isTrue("fast fail: not all delivered", !fast.allDelivered());

        ProvisioningReport all = new ProvisioningReport();
        for (ProvisioningReport.Capability c : ProvisioningReport.Capability.values()) all.record(c, LinkStatus.SUCCESS);
        T.isTrue("everything delivered", all.allDelivered());

        T.section("ProvisioningReport: pure read-back verifiers");
        T.isTrue("live SYSTEM_ALERT_WINDOW allow line",
                ProvisioningReport.isAppOpAllowed("SYSTEM_ALERT_WINDOW: allow; time=+2h7m23s145ms ago (running)"));
        T.isTrue("live RUN_IN_BACKGROUND allow line",
                ProvisioningReport.isAppOpAllowed("RUN_IN_BACKGROUND: allow"));
        T.isTrue("live No operations Default mode default rejected",
                !ProvisioningReport.isAppOpAllowed("No operations.\nDefault mode: default"));
        T.isTrue("Error output rejected",
                !ProvisioningReport.isAppOpAllowed("Error: Unknown operation string: REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"));
        T.isTrue("ignore output rejected",
                !ProvisioningReport.isAppOpAllowed("SYSTEM_ALERT_WINDOW: ignore"));
        T.isTrue("deny output rejected",
                !ProvisioningReport.isAppOpAllowed("RUN_ANY_IN_BACKGROUND: deny"));
        T.isTrue("null appops rejected", !ProvisioningReport.isAppOpAllowed(null));

        T.isTrue("deviceidle user entry matches exact package",
                ProvisioningReport.isDeviceIdleWhitelisted(
                        "system-excidle,com.foo,1000\r\nuser,com.mk.aebmanager,10104\r\n", "com.mk.aebmanager"));
        T.isTrue("deviceidle system-excidle matches exact package",
                ProvisioningReport.isDeviceIdleWhitelisted("system-excidle,com.mk.aebmanager,10104", "com.mk.aebmanager"));
        T.isTrue("deviceidle dot is literal, not regex wildcard",
                !ProvisioningReport.isDeviceIdleWhitelisted("user,comXmkXaebmanager,10104", "com.mk.aebmanager"));
        T.isTrue("deviceidle prefix mismatch rejected",
                !ProvisioningReport.isDeviceIdleWhitelisted("user,com.mk.aebmanager.extra,10104", "com.mk.aebmanager"));
        T.isTrue("deviceidle empty pkg rejected",
                !ProvisioningReport.isDeviceIdleWhitelisted("user,com.mk.aebmanager,10104", ""));

        T.isTrue("standby 10 active", ProvisioningReport.isStandbyBucketActive("10\n"));
        T.isTrue("standby 5 exempted", ProvisioningReport.isStandbyBucketActive("5"));
        T.isTrue("standby word active", ProvisioningReport.isStandbyBucketActive("ACTIVE"));
        T.isTrue("standby 0 sentinel rejected", !ProvisioningReport.isStandbyBucketActive("0"));
        T.isTrue("standby -1 sentinel rejected", !ProvisioningReport.isStandbyBucketActive("-1"));
        T.isTrue("standby 20 working_set rejected", !ProvisioningReport.isStandbyBucketActive("20"));
        T.isTrue("standby garbage rejected", !ProvisioningReport.isStandbyBucketActive("Error"));
    }
}
