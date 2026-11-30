package com.byd.aebtoggle.core;

/**
 * Transport status of an ADB call (shared across core and the Android transport layer).
 */
public enum LinkStatus {
    SUCCESS,
    AUTH_FAIL,
    TIMEOUT,
    CLOSED,
    ERROR
}
