package com.wheelchairdrivecontroller.ble;

final class SmoovSocRequest {
    private boolean started;
    private int pendingTelegramId = -1;

    boolean isStarted() {
        return started;
    }

    void start(int telegramId) {
        if (started || telegramId < 0 || telegramId > 255) {
            throw new IllegalStateException("Ungültige oder bereits gestartete SOC-Abfrage");
        }
        started = true;
        pendingTelegramId = telegramId;
    }

    boolean matchesTid(int telegramId) {
        return pendingTelegramId >= 0 && pendingTelegramId == telegramId;
    }

    boolean matchesResponse(int telegramId, int sourceId, int destId) {
        return matchesTid(telegramId) && sourceId == 0x01 && destId == 0x05;
    }

    boolean isPending() {
        return pendingTelegramId >= 0;
    }

    void complete() {
        pendingTelegramId = -1;
    }

    void reset() {
        started = false;
        pendingTelegramId = -1;
    }
}
