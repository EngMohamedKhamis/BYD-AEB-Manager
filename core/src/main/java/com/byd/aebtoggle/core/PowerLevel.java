package com.byd.aebtoggle.core;

/**
 * Vehicle ignition / power level from BYDAutoBodyworkDevice (device 1001, feature 315621418 / 0x12d0002a).
 *
 * Verified DiLink 5.0 constants: 0=OFF, 1=ACC, 2=ON, 3=OK, 4=FAKE_OK, 255=INVALID.
 * Strictly observe + additive ignition trigger only: no value may ever block or delay disabling AEB.
 */
public enum PowerLevel {
    UNKNOWN(-1),
    OFF(0),
    ACC(0),
    ON(1),
    OK(2),
    FAKE_OK(0);

    private final int driveStage;

    PowerLevel(int driveStage) {
        this.driveStage = driveStage;
    }

    public static PowerLevel fromValue(long v) {
        if (v == 0L) return OFF;
        if (v == 1L) return ACC;
        if (v == 2L) return ON;
        if (v == 3L) return OK;
        if (v == 4L) return FAKE_OK;
        return UNKNOWN;
    }

    /**
     * Returns {@code true} when transitioning upward to a higher active stage:
     * {@code OFF/ACC/FAKE_OK -> ON/OK} or EV {@code ON(2) -> OK(3)} (Brake + Start green READY).
     * Never blocks or delays disabling AEB.
     */
    public boolean isPowerUpTo(PowerLevel next) {
        return next != null && this.driveStage >= 0 && next.driveStage > 0 && next.driveStage > this.driveStage;
    }
}
