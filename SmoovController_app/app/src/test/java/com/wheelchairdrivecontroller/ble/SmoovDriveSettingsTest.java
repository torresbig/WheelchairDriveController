package com.wheelchairdrivecontroller.ble;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SmoovDriveSettingsTest {
    @Test
    public void writesOnlyChangedFieldsAndPreservesTheCompleteSnapshot() {
        byte[] received = {40, 4, 87, 38, 22, 45, 16, 0, 50, 0, 50};
        SmoovDriveSettings settings = new SmoovDriveSettings(received);
        received[0] = 0;
        assertArrayEquals(new byte[]{0, 40, 4, 87, 38, 22, 45, 16, 0, 100, 0, 85},
                settings.toWritePayload(null, 10, 85));
        assertEquals(1111, settings.getMaxSpeedMmPerSec());
        assertEquals(50, settings.getSpeedStepHundredthsKmh());
        assertEquals(50, settings.getRampUp());
    }

    @Test
    public void maximumSpeedUsesOriginalAppConversionAndSixKmhLimit() {
        SmoovDriveSettings settings = new SmoovDriveSettings(new byte[11]);
        byte[] written = settings.toWritePayload(60, null, null);
        assertEquals(1666, ((written[2] & 0xff) << 8) | (written[3] & 0xff));
    }

    @Test
    public void myChangesKeepLicensedMaximumAndOtherParameters() {
        byte[] snapshot = {40, 16, 0, 38, 22, 45, 16, 0, 50, 0, 50};
        SmoovDriveSettings settings = new SmoovDriveSettings(snapshot);
        assertArrayEquals(new byte[]{0, 55, 16, 0, 38, 22, 45, 16, 0, 100, 0, 85},
                settings.toMyWritePayload(55, 10, 85));
        assertEquals(40, settings.getMotorSupport());
    }

    @Test
    public void cutoffChangePreservesOtherFields() {
        SmoovDriveSettings settings = new SmoovDriveSettings(
                new byte[]{40, 16, 0, 38, 22, 45, 16, 0, 50, 0, 50});
        assertEquals(45, settings.getCutoffAngle());
        assertArrayEquals(new byte[]{0, 40, 16, 0, 48, 32, 55, 17, 0, 50, 0, 50},
                settings.toMyWritePayload(null, null, null, 55, SmoovDriveSettings.PerformanceMode.SOFT));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnknownCutoffAngle() {
        SmoovDriveSettings.validateMyChanges(null, null, null, 51);
    }

    @Test(expected = IllegalArgumentException.class)
    public void cutoffRequiresKnownPerformanceMode() {
        new SmoovDriveSettings(new byte[]{40, 16, 0, 38, 22, 45, 16, 0, 50, 0, 50})
                .toMyWritePayload(null, null, null, 50);
    }

    @Test(expected = IllegalArgumentException.class)
    public void unsupportedSportCombinationIsNotWritten() {
        new SmoovDriveSettings(new byte[]{40, 16, 0, 38, 22, 45, 16, 0, 50, 0, 50})
                .toMyWritePayload(null, null, null, 50, SmoovDriveSettings.PerformanceMode.SPORT);
    }

    @Test
    public void sportPerformanceUsesCurrentAngleAndSpeed() {
        SmoovDriveSettings settings = new SmoovDriveSettings(
                new byte[]{40, 7, (byte) 0x98, 38, 22, 50, 16, 0, 50, 0, 50});
        assertArrayEquals(new byte[]{0, 40, 7, (byte) 0x98, 43, 27, 50, 6, 0, 50, 0, 50},
                settings.toMyWritePayload(null, null, null, null, SmoovDriveSettings.PerformanceMode.SPORT));
    }

    @Test
    public void performanceUsesSpeedBoundariesWithoutChangingSpeed() {
        int[] speeds = {1111, 1112, 1944, 1945, 2222, 2223, 2500, 2501, 2777, 2778};
        int[] soft = {32, 22, 22, 12, 12, 12, 12, 12, 12, 12};
        int[] sport = {6, 6, 6, 7, 7, 8, 8, 10, 10};
        for (int i = 0; i < speeds.length; i++) {
            byte[] snapshot = {40, (byte) (speeds[i] >>> 8), (byte) speeds[i], 38, 22, 50, 16, 0, 50, 0, 50};
            SmoovDriveSettings settings = new SmoovDriveSettings(snapshot);
            byte[] softWrite = settings.toMyWritePayload(null, null, null, null, SmoovDriveSettings.PerformanceMode.SOFT);
            assertEquals(soft[i], softWrite[7] & 0xff);
            assertEquals(snapshot[1], softWrite[2]);
            assertEquals(snapshot[2], softWrite[3]);
            if (i < sport.length) {
                byte[] sportWrite = settings.toMyWritePayload(null, null, null, null, SmoovDriveSettings.PerformanceMode.SPORT);
                assertEquals(sport[i], sportWrite[7] & 0xff);
            }
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnknownMySupport() {
        new SmoovDriveSettings(new byte[11]).toMyWritePayload(54, null, null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidSnapshotBeforeWritingMy() {
        new SmoovDriveSettings(new byte[11]).toMyWritePayload(55, null, null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsLicensedSpeedRange() {
        new SmoovDriveSettings(new byte[11]).toWritePayload(65, null, null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnknownRampValue() {
        new SmoovDriveSettings(new byte[11]).toWritePayload(null, null, 86);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsTruncatedParameters() {
        new SmoovDriveSettings(new byte[10]);
    }
}
