package com.wheelchairdrivecontroller.ble;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class SmoovSignalMonitorTest {
    @Test
    public void rejectsInvalidThresholds() {
        assertThrows(IllegalArgumentException.class, () -> new SmoovSignalMonitor(-90, -90, -70));
        assertThrows(IllegalArgumentException.class, () -> new SmoovSignalMonitor(-128, -90, -70));
        assertThrows(IllegalArgumentException.class, () -> new SmoovSignalMonitor(-90, -80, 21));
    }

    @Test
    public void requiresConsecutiveSamplesAndUsesRecoveryHysteresis() {
        SmoovSignalMonitor m = new SmoovSignalMonitor(-95, -85, -75);
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-86, 0));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-84, 5_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-86, 10_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-86, 15_000));
        assertEquals(SmoovSignalMonitor.Event.WARNING, m.sample(-86, 20_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-96, 25_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-96, 30_000));
        assertEquals(SmoovSignalMonitor.Event.STANDBY, m.sample(-96, 35_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-96, 40_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-74, 45_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-74, 50_000));
        assertEquals(SmoovSignalMonitor.Event.RECOVERED, m.sample(-74, 55_000));
    }

    @Test
    public void invalidAndStaleSamplesDoNotCompleteASequence() {
        SmoovSignalMonitor m = new SmoovSignalMonitor(-95, -85, -75);
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-96, 0));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-96, 5_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(127, 10_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-96, 15_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-96, 40_000));
        assertEquals(SmoovSignalMonitor.Event.NONE, m.sample(-96, 45_000));
        assertEquals(SmoovSignalMonitor.Event.STANDBY, m.sample(-96, 50_000));
    }

    @Test
    public void rearmAllowsNewStandbyAfterRecovery() {
        SmoovSignalMonitor m = new SmoovSignalMonitor(-95, -85, -75);
        m.sample(-96, 0);
        m.sample(-96, 5_000);
        assertEquals(SmoovSignalMonitor.Event.STANDBY, m.sample(-96, 10_000));
        m.rearm();
        m.sample(-96, 15_000);
        m.sample(-96, 20_000);
        assertEquals(SmoovSignalMonitor.Event.STANDBY, m.sample(-96, 25_000));
    }
}
