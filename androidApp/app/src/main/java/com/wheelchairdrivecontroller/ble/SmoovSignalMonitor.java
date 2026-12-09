package com.wheelchairdrivecontroller.ble;

/** Evaluates consecutive, fresh RSSI measurements using user-selected thresholds. */
public final class SmoovSignalMonitor {
    public enum Event { NONE, WARNING, STANDBY, RECOVERED }

    private static final long MAX_SAMPLE_AGE_MS = 20_000;
    private static final int REQUIRED_SAMPLES = 3;
    private final int standby;
    private final int warning;
    private final int recovery;
    private int warningSamples;
    private int standbySamples;
    private int recoverySamples;
    private long lastSampleAt = -1;
    private boolean warned;
    private boolean standbyRequested;

    public SmoovSignalMonitor(int standby, int warning, int recovery) {
        if (standby < -127 || recovery > 20 || standby >= warning || warning >= recovery) {
            throw new IllegalArgumentException("Expected -127 <= standby < warning < recovery <= 20");
        }
        this.standby = standby;
        this.warning = warning;
        this.recovery = recovery;
    }

    public Event sample(int rssi, long nowMs) {
        if (rssi < -127 || rssi > 20 || nowMs < 0) {
            invalidate();
            return Event.NONE;
        }
        if (lastSampleAt >= 0 && (nowMs < lastSampleAt || nowMs - lastSampleAt > MAX_SAMPLE_AGE_MS)) {
            resetSamples();
        }
        lastSampleAt = nowMs;
        warningSamples = rssi <= warning ? Math.min(REQUIRED_SAMPLES, warningSamples + 1) : 0;
        standbySamples = rssi <= standby ? Math.min(REQUIRED_SAMPLES, standbySamples + 1) : 0;
        recoverySamples = rssi >= recovery ? Math.min(REQUIRED_SAMPLES, recoverySamples + 1) : 0;
        if (!standbyRequested && standbySamples >= REQUIRED_SAMPLES) {
            standbyRequested = true;
            warned = true;
            return Event.STANDBY;
        }
        if (!warned && warningSamples >= REQUIRED_SAMPLES) {
            warned = true;
            return Event.WARNING;
        }
        if (warned && recoverySamples >= REQUIRED_SAMPLES) {
            warned = false;
            standbyRequested = false;
            warningSamples = 0;
            standbySamples = 0;
            return Event.RECOVERED;
        }
        return Event.NONE;
    }

    public void invalidate() {
        lastSampleAt = -1;
        resetSamples();
    }

    public void rearm() {
        invalidate();
        warned = false;
        standbyRequested = false;
    }

    public boolean hasStableRecovery() {
        return recoverySamples >= REQUIRED_SAMPLES;
    }

    private void resetSamples() {
        warningSamples = 0;
        standbySamples = 0;
        recoverySamples = 0;
    }
}
