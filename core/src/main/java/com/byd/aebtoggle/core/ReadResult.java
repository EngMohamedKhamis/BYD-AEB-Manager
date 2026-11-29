package com.byd.aebtoggle.core;

/**
 * Outcome of one blocking read of the AEB property. It carries the same information as
 * AdbHelper.queryAebStatus() plus AdbHelper.lastRawStatus, but in one immutable value.
 */
public final class ReadResult {
    public final Aeb aeb;
    public final LinkStatus link;
    public final PowerLevel power;

    private ReadResult(Aeb aeb, LinkStatus link, PowerLevel power) {
        this.aeb = aeb;
        this.link = link;
        this.power = power == null ? PowerLevel.UNKNOWN : power;
    }

    public static ReadResult off() {
        return off(PowerLevel.UNKNOWN);
    }

    public static ReadResult off(PowerLevel power) {
        return new ReadResult(Aeb.OFF, LinkStatus.SUCCESS, power);
    }

    public static ReadResult on() {
        return on(PowerLevel.UNKNOWN);
    }

    public static ReadResult on(PowerLevel power) {
        return new ReadResult(Aeb.ON, LinkStatus.SUCCESS, power);
    }

    /**
     * The transport failed, or the reply could not be understood. link is the raw transport
     * status and may itself be SUCCESS (reply received but not parseable).
     */
    public static ReadResult failed(LinkStatus link) {
        return failed(link, PowerLevel.UNKNOWN);
    }

    public static ReadResult failed(LinkStatus link, PowerLevel power) {
        return new ReadResult(Aeb.UNKNOWN, link == null ? LinkStatus.ERROR : link, power);
    }

    /** True when there is no usable AEB reading (old name: TRANSPORT_FAILURE). */
    public boolean isFailure() {
        return aeb == Aeb.UNKNOWN;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ReadResult)) return false;
        ReadResult other = (ReadResult) o;
        return aeb == other.aeb && link == other.link && power == other.power;
    }

    @Override
    public int hashCode() {
        return (aeb.hashCode() * 31 + link.hashCode()) * 31 + power.hashCode();
    }

    @Override
    public String toString() {
        return "ReadResult{" + aeb + "," + link + "," + power + "}";
    }
}
