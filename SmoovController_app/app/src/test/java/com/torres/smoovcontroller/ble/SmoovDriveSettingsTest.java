package com.torres.smoovcontroller.ble;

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
