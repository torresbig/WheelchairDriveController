package com.wheelchairdrivecontroller.ble;

import java.util.Arrays;

public final class SmoovDriveSettings {
    public enum PerformanceMode { SOFT, SPORT }
    private static final int PAYLOAD_SIZE = 11;
    private static final int[] RAMP_VALUES = {
            10, 20, 30, 40, 50, 60, 70, 80, 85, 90,
            100, 110, 120, 130, 140, 150, 160, 170, 180, 190
    };
    private static final int[] SUPPORT_VALUES = {10, 20, 30, 40, 50, 55};
    private static final int[] CUTOFF_VALUES = {35, 40, 45, 50, 55};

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

    public int getMotorSupport() {
        return payload[0] & 0xff;
    }

    public int getSpeedStepHundredthsKmh() {
        return readUnsignedShort(7);
    }

    public int getRampUp() {
        return readUnsignedShort(9);
    }

    public int getCutoffAngle() {
        return payload[5] & 0xff;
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

    public byte[] toMyWritePayload(Integer support, Integer speedStepTenthsKmh, Integer rampUp) {
        return toMyWritePayload(support, speedStepTenthsKmh, rampUp, null);
    }

    public byte[] toMyWritePayload(Integer support, Integer speedStepTenthsKmh, Integer rampUp,
                                   Integer cutoffAngle) {
        return toMyWritePayload(support, speedStepTenthsKmh, rampUp, cutoffAngle, null);
    }

    public byte[] toMyWritePayload(Integer support, Integer speedStepTenthsKmh, Integer rampUp,
                                   Integer cutoffAngle, PerformanceMode performanceMode) {
        validateMyChanges(support, speedStepTenthsKmh, rampUp, cutoffAngle);
        if (cutoffAngle != null && performanceMode == null) {
            throw new IllegalArgumentException("Für den Abschaltwinkel Soft oder Sport auswählen");
        }
        if (getMotorSupport() < 10 || getMotorSupport() > 100 ||
                getMaxSpeedMmPerSec() < 556 || getMaxSpeedMmPerSec() > 5556 ||
                (payload[3] & 0xff) > 180 || (payload[4] & 0xff) > 180 ||
                (payload[5] & 0xff) > 90 || (payload[6] & 0xff) == 0 ||
                getSpeedStepHundredthsKmh() < 1 || getSpeedStepHundredthsKmh() > 500) {
            throw new IllegalArgumentException("Gelesene Fahrparameter sind ungültig; keine Änderung gesendet");
        }
        byte[] write = toWritePayload(null, speedStepTenthsKmh, rampUp);
        if (support != null) write[1] = support.byteValue();
        if (cutoffAngle != null) write[6] = cutoffAngle.byteValue();
        if (performanceMode != null) {
            int angle = cutoffAngle != null ? cutoffAngle : getCutoffAngle();
            int index = Arrays.binarySearch(CUTOFF_VALUES, angle);
            if (index < 0) throw new IllegalArgumentException("Gelesener Abschaltwinkel ist nicht unterstützt");
            int speed = getMaxSpeedMmPerSec() * 36;
            int reduction;
            if (performanceMode == PerformanceMode.SOFT) {
                int[][] values = {
                        {18, 8, 7}, {21, 11, 8}, {12, 12, 9},
                        {32, 22, 12}, {37, 27, 17}
                };
                reduction = values[index][speed <= 40000 ? 0 : speed <= 70000 ? 1 : 2];
            } else {
                int[][] values = {
                        {3, 6, 6, 6}, {6, 2, 2, 2}, {5, 3, 3, 3},
                        {6, 7, 8, 10}, {6, 8, 10, 12}
                };
                if (index >= 3 && speed > 100000) {
                    throw new IllegalArgumentException("Sport-Einstellung für diese Geschwindigkeit nicht verfügbar");
                }
                reduction = values[index][speed <= 70000 ? 0 : speed <= 80000 ? 1 : speed <= 90000 ? 2 : 3];
            }
            write[4] = (byte) (angle - 7);
            write[5] = (byte) (angle - 23);
            write[7] = (byte) reduction;
        }
        return write;
    }

    public static void validateMyChanges(Integer support, Integer speedStepTenthsKmh, Integer rampUp) {
        validateMyChanges(support, speedStepTenthsKmh, rampUp, null);
    }

    public static void validateMyChanges(Integer support, Integer speedStepTenthsKmh, Integer rampUp,
                                         Integer cutoffAngle) {
        if (support != null && Arrays.binarySearch(SUPPORT_VALUES, support) < 0) {
            throw new IllegalArgumentException("Unterstützung: 10, 20, 30, 40, 50 oder 55 Prozent");
        }
        if (speedStepTenthsKmh != null && (speedStepTenthsKmh < 1 || speedStepTenthsKmh > 10)) {
            throw new IllegalArgumentException("Speed-Schrittweite: 0,1 bis 1,0 km/h");
        }
        if (rampUp != null && Arrays.binarySearch(RAMP_VALUES, rampUp) < 0) {
            throw new IllegalArgumentException("Unzulässiger Beschleunigungswert");
        }
        if (cutoffAngle != null && Arrays.binarySearch(CUTOFF_VALUES, cutoffAngle) < 0) {
            throw new IllegalArgumentException("Abschaltwinkel: 35, 40, 45, 50 oder 55");
        }
    }

    private int readUnsignedShort(int offset) {
        return ((payload[offset] & 0xff) << 8) | (payload[offset + 1] & 0xff);
    }

    private static void writeShort(byte[] destination, int offset, int value) {
        destination[offset] = (byte) (value >>> 8);
        destination[offset + 1] = (byte) value;
    }
}
