package com.torres.smoovcontroller.ble;

import java.util.Arrays;

public final class SmoovDriveSettings {
    private static final int PAYLOAD_SIZE = 11;
    private static final int[] RAMP_VALUES = {
            10, 20, 30, 40, 50, 60, 70, 80, 85, 90,
            100, 110, 120, 130, 140, 150, 160, 170, 180, 190
    };

    private final byte[] payload;

    public SmoovDriveSettings(byte[] payload) {
        if (payload == null || payload.length != PAYLOAD_SIZE) {
            throw new IllegalArgumentException("Fahrparameter-Antwort muss 11 Bytes enthalten");
        }
        this.payload = payload.clone();
    }

    public int getMaxSpeedMmPerSec() {
        return readUnsignedShort(1);
    }

    public int getSpeedStepHundredthsKmh() {
        return readUnsignedShort(7);
    }

    public int getRampUp() {
        return readUnsignedShort(9);
    }

    public byte[] toReadPayload() {
        return payload.clone();
    }

    public byte[] toWritePayload(Integer maxSpeedTenthsKmh, Integer speedStepTenthsKmh,
                                 Integer rampUp) {
        byte[] write = new byte[PAYLOAD_SIZE + 1];
        System.arraycopy(payload, 0, write, 1, PAYLOAD_SIZE);
        if (maxSpeedTenthsKmh != null) {
            if (maxSpeedTenthsKmh < 20 || maxSpeedTenthsKmh > 60 || maxSpeedTenthsKmh % 5 != 0) {
                throw new IllegalArgumentException("Höchstgeschwindigkeit: 2,0 bis 6,0 km/h in 0,5er-Schritten");
            }
            int raw = (int) (((maxSpeedTenthsKmh / 10.0f) / 3.6f) * 1000.0f);
            writeShort(write, 2, raw);
        }
        if (speedStepTenthsKmh != null) {
            if (speedStepTenthsKmh < 1 || speedStepTenthsKmh > 10) {
                throw new IllegalArgumentException("Speed-Schrittweite: 0,1 bis 1,0 km/h");
            }
            writeShort(write, 8, speedStepTenthsKmh * 10);
        }
        if (rampUp != null) {
            if (Arrays.binarySearch(RAMP_VALUES, rampUp) < 0) {
                throw new IllegalArgumentException("Unzulässiger Beschleunigungswert");
            }
            writeShort(write, 10, rampUp);
        }
        return write;
    }

    private int readUnsignedShort(int offset) {
        return ((payload[offset] & 0xff) << 8) | (payload[offset + 1] & 0xff);
    }

    private static void writeShort(byte[] destination, int offset, int value) {
        destination[offset] = (byte) (value >>> 8);
        destination[offset + 1] = (byte) value;
    }
}
