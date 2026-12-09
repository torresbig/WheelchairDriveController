package com.wheelchairdrivecontroller.ble;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SmoovDriveCommandTrackerTest {
    @Test
    public void matchesOnlyAddressedAckWithSameTidAndService() {
        SmoovDriveCommandTracker tracker = new SmoovDriveCommandTracker();
        SmoovDriveCommandTracker.Request request = tracker.add(0x84, 0x01, 0x42);

        assertNull(tracker.complete(1, 5, 0x85, 1, 0xFF, 1));
        assertNull(tracker.complete(1, 5, 0x84, 0x7F, 0xFF, 1));
        assertNull(tracker.complete(1, 4, 0x84, 1, 0xFF, 1));
        assertNull(tracker.complete(1, 5, 0x84, 1, 0x12, 1));
        assertNull(tracker.complete(1, 5, 0x84, 1, 0xFF, 2));
        assertSame(request, tracker.complete(1, 5, 0x84, 1, 0xFF, 1));
        assertNull(tracker.complete(1, 5, 0x84, 1, 0xFF, 1));
    }

    @Test
    public void tracksConcurrentCommandsIndependently() {
        SmoovDriveCommandTracker tracker = new SmoovDriveCommandTracker();
        SmoovDriveCommandTracker.Request first = tracker.add(0x82, 0, 0x10);
        SmoovDriveCommandTracker.Request second = tracker.add(0x83, 1, 0x52);
        assertNull(tracker.add(0x83, 1, 0x42));
        assertSame(second, tracker.complete(1, 5, 0x83, 1, 0xFF, 1));
        assertSame(first, tracker.complete(1, 5, 0x82, 0, 0xFF, 1));
        assertFalse(tracker.tryExpire(second));
    }

    @Test
    public void timeoutQuarantinesTidUntilConnectionIsReset() {
        SmoovDriveCommandTracker tracker = new SmoovDriveCommandTracker();
        SmoovDriveCommandTracker.Request first = tracker.add(0x84, 1, 0x42);
        assertTrue(tracker.tryExpire(first));
        assertNull(tracker.complete(1, 5, 0x84, 1, 0xFF, 1));
        assertNull(tracker.add(0x84, 1, 0x42));
        assertNotNull(tracker.add(0x85, 1, 0x42));

        tracker.clear();
        SmoovDriveCommandTracker.Request next = tracker.add(0x84, 1, 0x42);
        assertNotNull(next);
        assertFalse(tracker.tryExpire(first));
        assertSame(next, tracker.complete(1, 5, 0x84, 1, 0xFF, 1));
    }

    @Test
    public void pendingCheckUsesRequestIdentity() {
        SmoovDriveCommandTracker tracker = new SmoovDriveCommandTracker();
        SmoovDriveCommandTracker.Request request = tracker.add(0x84, 1, 0x42);
        assertTrue(tracker.isPending(request));
        assertFalse(tracker.isPending(new SmoovDriveCommandTracker.Request(0x84, 1, 0x42)));
        assertTrue(tracker.tryExpire(request));
        assertFalse(tracker.isPending(request));
    }

    @Test
    public void completeControlUnitMatches32EndpointAck() {
        SmoovDriveCommandTracker tracker = new SmoovDriveCommandTracker();
        SmoovDriveCommandTracker.Request request = tracker.add(0x80, 0, 0x10);

        // F6-path complete() should fail for 32-path ACKs (32-path ACK has destId=4, not 5)
        assertNull(tracker.complete(1, 4, 0x80, 0, 0xFF, 1));

        // 32-path completeControlUnit() should work (ignores source/dest)
        assertSame(request, tracker.completeControlUnit(0x80, 0, 0xFF, 1));
        assertNull(tracker.completeControlUnit(0x80, 0, 0xFF, 1));
    }

    @Test
    public void completeControlUnitRejectsWrongServiceOrParam() {
        SmoovDriveCommandTracker tracker = new SmoovDriveCommandTracker();
        SmoovDriveCommandTracker.Request request = tracker.add(0x81, 1, 0x52);

        // Wrong param (not ACK)
        assertNull(tracker.completeControlUnit(0x81, 1, 0x12, 1));
        // Wrong payload length (not 1)
        assertNull(tracker.completeControlUnit(0x81, 1, 0xFF, 2));
        // Wrong telegramId
        assertNull(tracker.completeControlUnit(0x82, 1, 0xFF, 1));
    }
}
