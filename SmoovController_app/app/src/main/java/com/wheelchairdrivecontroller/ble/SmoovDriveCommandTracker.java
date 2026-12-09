package com.wheelchairdrivecontroller.ble;

import com.wheelchairdrivecontroller.crypto.SmoovProtocol;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

final class SmoovDriveCommandTracker {
    static final class Request {
        final int telegramId;
        final int serviceId;
        final int paramId;
        volatile boolean completed = false;
        volatile boolean gattStarted = false;

        Request(int telegramId, int serviceId, int paramId) {
            this.telegramId = telegramId;
            this.serviceId = serviceId;
            this.paramId = paramId;
        }
    }

    private final Map<Integer, Request> pending = new HashMap<>();
    private final Set<Integer> expiredTelegramIds = new HashSet<>();

    synchronized Request add(int telegramId, int serviceId, int paramId) {
        if (pending.containsKey(telegramId) || expiredTelegramIds.contains(telegramId)) return null;
        Request request = new Request(telegramId, serviceId, paramId);
        pending.put(telegramId, request);
        return request;
    }

    synchronized Request complete(int sourceId, int destinationId, int telegramId, int serviceId,
                                  int paramId, int payloadLength) {
        Request request = pending.get(telegramId);
        if (sourceId != (SmoovProtocol.DEST_ID_SMOOV & 0xFF)
                || destinationId != (SmoovProtocol.SRC_ID_SMARTPHONE & 0xFF)
                || paramId != (SmoovProtocol.PID_ACKNOWLEDGE & 0xFF)
                || payloadLength != 1
                || request == null || request.serviceId != serviceId) {
            return null;
        }
        pending.remove(telegramId);
        request.completed = true;
        return request;
    }

    /**
     * Complete a drive command for the 32-endpoint (Control Unit) path.
     * 32-path ACKs have SRC=0x01 (SMOOV), DST=0x04 (ECS/Remote).
     */
    synchronized Request completeControlUnit(int telegramId, int serviceId, int paramId, int payloadLength) {
        Request request = pending.get(telegramId);
        if (paramId != (SmoovProtocol.PID_ACKNOWLEDGE & 0xFF)
                || payloadLength != 1
                || request == null || request.serviceId != serviceId) {
            return null;
        }
        pending.remove(telegramId);
        request.completed = true;
        return request;
    }

    synchronized boolean remove(Request request) {
        if (pending.get(request.telegramId) != request) return false;
        pending.remove(request.telegramId);
        request.completed = true;
        return true;
    }

    synchronized void cancelQueuedSpeed(int telegramId) {
        Request request = pending.get(telegramId);
        if (request != null
                && request.serviceId == (SmoovProtocol.SERVICE_ID_DRIVE_CTRL & 0xFF)
                && request.paramId == (SmoovProtocol.PID_REMOTE_SPEED_STEP & 0xFF)) {
            remove(request);
        }
    }

    synchronized void cancelQueuedWake(int telegramId) {
        Request request = pending.get(telegramId);
        if (request != null
                && request.serviceId == (SmoovProtocol.SERVICE_ID_DRIVE_CTRL & 0xFF)
                && request.paramId == (SmoovProtocol.PID_SYSTEM_MODE & 0xFF)) {
            remove(request);
        }
    }

    synchronized Request findSpeed(int telegramId) {
        Request request = pending.get(telegramId);
        return request != null
                && request.serviceId == (SmoovProtocol.SERVICE_ID_DRIVE_CTRL & 0xFF)
                && request.paramId == (SmoovProtocol.PID_REMOTE_SPEED_STEP & 0xFF) ? request : null;
    }

    synchronized boolean isPending(Request request) {
        return pending.get(request.telegramId) == request && !request.completed;
    }

    /** Atomically expire request if still pending; returns true if timeout should be reported. */
    synchronized boolean tryExpire(Request request) {
        if (pending.get(request.telegramId) != request || request.completed) {
            return false;
        }
        pending.remove(request.telegramId);
        request.completed = true;
        expiredTelegramIds.add(request.telegramId);
        return true;
    }

    synchronized void clear() {
        pending.clear();
        expiredTelegramIds.clear();
    }
}
