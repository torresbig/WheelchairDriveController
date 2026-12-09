package com.wheelchairdrivecontroller.ble;

import com.wheelchairdrivecontroller.crypto.SmoovPacketBuilder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class SmoovControlUnitSessionTest {

    private static final int BATTERY = 25;

    private final SmoovControlUnitSession session =
            new SmoovControlUnitSession(() -> BATTERY);
    private long now = 1_000;

    private static byte[] spp(int tid, int src, int dst, int sid, int pid, int... payload) {
        byte[] packet = new byte[6 + payload.length];
        packet[0] = 1;
        packet[1] = (byte) tid;
        packet[2] = (byte) src;
        packet[3] = (byte) dst;
        packet[4] = (byte) sid;
        packet[5] = (byte) pid;
        for (int i = 0; i < payload.length; i++) packet[6 + i] = (byte) payload[i];
        return packet;
    }

    /** What the drive answered in the capture: writes get an ACK, reads get a PID 0x12 status. */
    private static byte[] driveReply(byte[] request) {
        int tid = request[1] & 0xFF;
        int sid = request[4] & 0xFF;
        int pid = request[5] & 0xFF;
        if (pid != 0x11) return spp(tid, 1, 4, sid, 0xFF, 0);
        switch (sid) {
            case 0x01: return spp(tid, 1, 4, sid, 0x12, 1);
            case 0x05: return spp(tid, 1, 4, sid, 0x12, 0x55, 0x00);
            case 0x7F: return spp(tid, 1, 4, sid, 0x12, 0);
            default: throw new AssertionError("unexpected read SID " + sid);
        }
    }

    private byte[] nextDueRequest() {
        for (int i = 0; i < 100; i++) {
            byte[] request = session.nextRequest(now);
            if (request != null) return request;
            now += 50;
        }
        throw new AssertionError("no request became due");
    }

    /** Sends the next request, delivers the drive's reply and returns the ACK the session produced. */
    private byte[][] runStep() {
        byte[] request = nextDueRequest();
        byte[] ack = session.handleIncoming(driveReply(request), now);
        return new byte[][] {request, ack};
    }

    @Test
    public void followsTheCapturedInitAndPollSequence() {
        session.start(now);
        String[] expected = {
                "81 01/10 01", "82 7F/11", "83 0A/40 12", "84 01/11", "85 0A/20 56020001",
                "86 05/11", "87 0A/50 303132333332303030363538", "88 08/10 19",
                // capture continues with the poll loop: error, mode, LEDs, battery
                "89 7F/11", "8A 01/11", "8B 05/11", "8C 08/10 19",
                "8D 7F/11", "8E 01/11", "8F 05/11", "90 08/10 19",
        };
        List<String> actual = new ArrayList<>();
        for (int i = 0; i < expected.length; i++) {
            byte[] request = runStep()[0];
            StringBuilder line = new StringBuilder(String.format("%02X %02X/%02X",
                    request[1] & 0xFF, request[4] & 0xFF, request[5] & 0xFF));
            if (request.length > 6) {
                line.append(' ');
                for (int j = 6; j < request.length; j++) line.append(String.format("%02X", request[j] & 0xFF));
            }
            actual.add(line.toString());
        }
        assertEquals(java.util.Arrays.asList(expected), actual);
        assertEquals(2, session.getCompletedCycles());
    }

    @Test
    public void requestsUseTheRemoteHeaderAndAcknowledgeEveryStatusReply() {
        session.start(now);
        byte[] first = nextDueRequest();
        assertArrayEquals(new byte[] {1, (byte) 0x81, 4, 0, 1, 0x10, 1}, first);
        assertNull(session.handleIncoming(driveReply(first), now));

        byte[][] step = runStep();
        assertArrayEquals(new byte[] {1, (byte) 0x82, 4, 0, 0x7F, 0x11}, step[0]);
        assertArrayEquals(new byte[] {1, (byte) 0x82, 4, 0, 0x7F, (byte) 0xFF, 0}, step[1]);
    }

    @Test
    public void injectedCommandUsesItsOwnTidAndDoesNotAdvanceThePollingSequence() {
        session.start(now);
        byte[] command = SmoovPacketBuilder.forControlUnit().buildWriteRemoteSpeed32((byte) 1);
        session.injectDriveCommand(command);

        byte[] injected = nextDueRequest();
        assertArrayEquals(command, injected);
        int tid = injected[1] & 0xFF;
        assertNull(session.handleIncoming(spp((tid + 1) & 0xFF, 1, 4, 1, 0xFF, 0), now));
        assertTrue(session.getState() == SmoovControlUnitSession.State.RUNNING);

        assertNull(session.handleIncoming(spp(tid, 1, 4, 1, 0xFF, 0), now));
        now += SmoovControlUnitSession.LOOP_STEP_INTERVAL_MS;
        byte[] firstPoll = session.nextRequest(now);
        assertNotNull(firstPoll);
        assertEquals((tid + 1) & 0xFF, firstPoll[1] & 0xFF);
        assertEquals(0x01, firstPoll[4] & 0xFF);
        assertEquals(0x10, firstPoll[5] & 0xFF);
    }

    @Test
    public void rapidSpeedStepsWaitForAckAndDoNotStarvePolling() {
        session.start(now);
        SmoovPacketBuilder builder = SmoovPacketBuilder.forControlUnit();
        for (int i = 0; i < 5; i++) {
            session.injectDriveCommand(builder.buildWriteRemoteSpeed32((byte) 1),
                    SmoovControlUnitSession.SPEED_ACK_GAP_MS);
        }
        now += SmoovControlUnitSession.INIT_STEP_INTERVAL_MS;
        for (int i = 0; i < 4; i++) {
            byte[] request = session.nextRequest(now);
            assertNotNull(request);
            assertEquals(0xE2, request[5] & 0xFF);
            assertNull(session.nextRequest(now + 1_000));
            session.handleIncoming(driveReply(request), now);
            assertNull(session.nextRequest(now + SmoovControlUnitSession.SPEED_ACK_GAP_MS - 1));
            now += SmoovControlUnitSession.SPEED_ACK_GAP_MS;
        }
        byte[] poll = session.nextRequest(now);
        assertNotNull(poll);
        assertEquals(0x10, poll[5] & 0xFF);
        assertTrue(session.hasInjectedCommands());
    }

    @Test
    public void speedNackPreventsQueuedSpeedFromBeingSent() {
        session.start(now);
        SmoovPacketBuilder builder = SmoovPacketBuilder.forControlUnit();
        session.injectDriveCommand(builder.buildWriteRemoteSpeed32((byte) 1),
                SmoovControlUnitSession.SPEED_ACK_GAP_MS);
        session.injectDriveCommand(builder.buildWriteRemoteSpeed32((byte) 1),
                SmoovControlUnitSession.SPEED_ACK_GAP_MS);
        now += SmoovControlUnitSession.INIT_STEP_INTERVAL_MS;
        byte[] first = session.nextRequest(now);
        assertNotNull(first);
        session.handleIncoming(spp(first[1] & 0xFF, 1, 4, 1, 0xFF, 0x80), now);
        assertEquals(SmoovControlUnitSession.State.FAILED, session.getState());
        assertNull(session.nextRequest(now + 10_000));
    }

    @Test
    public void simulatedLongPressKeepsPollingAndAcknowledgesStandbyUntilStopped() {
        assertFalse(session.isStandby());
        session.start(now);
        for (int i = 0; i < 8; i++) runStep();
        assertStatusRead(0x7F, 0);
        assertStatusRead(0x01, 1);
        assertFalse(session.isStandby());

        // Synthetic payloads exercise correlation only; these are not captured F2 data.
        for (int i = 0; i < 2; i++) {
            byte[] command = SmoovPacketBuilder.buildControlUnitPacket(
                    SmoovPacketBuilder.nextControlUnitTelegramId() & 0xFF,
                    (byte) 0x01, (byte) 0xF2, new byte[3]);
            session.injectDriveCommand(command);
            assertArrayEquals(command, nextDueRequest());
            assertNull(session.handleIncoming(driveReply(command), now));
        }

        assertStatusRead(0x05, 0x55, 0);
        assertBatteryWrite();
        assertStatusRead(0x7F, 0);
        assertStatusRead(0x01, 1);
        assertStatusRead(0x05, 0x55, 0);
        assertBatteryWrite();
        assertStatusRead(0x7F, 0);
        assertStatusRead(0x01, 2);
        assertEquals(2, session.getSystemMode());
        assertTrue(session.isStandby());
        assertEquals(SmoovControlUnitSession.State.RUNNING, session.getState());
        assertStatusRead(0x05, 0, 0);
        assertEquals(0, session.getLedMask());
        assertBatteryWrite();
        assertStatusRead(0x7F, 0);

        session.stop();
        assertEquals(SmoovControlUnitSession.State.STOPPED, session.getState());
        assertNull(session.nextRequest(now + 10_000));
    }

    @Test
    public void injectedRequestsWaitLongerThanTheCapturedF2AckGap() {
        session.start(now);
        byte[] first = syntheticF2();
        byte[] second = syntheticF2();
        session.injectDriveCommand(first);
        session.injectDriveCommand(second);
        assertArrayEquals(first, nextDueRequest());
        assertNull(session.handleIncoming(driveReply(first), now));

        assertNull(session.nextRequest(now + 25));
        assertArrayEquals(second, session.nextRequest(now + SmoovControlUnitSession.LOOP_STEP_INTERVAL_MS));
    }

    @Test
    public void simulatedF2NackOrMissingAckDoesNotContinuePolling() {
        session.start(now);
        byte[] first = syntheticF2();
        session.injectDriveCommand(first);
        assertArrayEquals(first, nextDueRequest());
        int tid = first[1] & 0xFF;
        assertNull(session.handleIncoming(spp((tid + 1) & 0xFF, 1, 4, 1, 0xFF, 0), now));
        assertNull(session.nextRequest(now + SmoovControlUnitSession.LOOP_STEP_INTERVAL_MS));
        assertTrue(session.checkTimeout(now + SmoovControlUnitSession.RESPONSE_TIMEOUT_MS + 1));
        assertEquals(SmoovControlUnitSession.State.FAILED, session.getState());
        assertNull(session.nextRequest(now + 10_000));

        session.start(now);
        byte[] second = syntheticF2();
        session.injectDriveCommand(second);
        assertArrayEquals(second, nextDueRequest());
        assertNull(session.handleIncoming(spp(second[1] & 0xFF, 1, 4, 1, 0xFF, 0x82), now));
        assertEquals(SmoovControlUnitSession.State.FAILED, session.getState());
        assertNull(session.nextRequest(now + 10_000));
    }

    @Test
    public void injectedStopCommandUsesBuilderAndReceivesAck() {
        session.start(now);
        // Run all init steps to reach loop phase (8 init steps)
        for (int i = 0; i < 8; i++) runStep();

        // Advance time past the next scheduled send time after the last init step
        now += SmoovControlUnitSession.INIT_STEP_INTERVAL_MS + 10;

        // Inject stop command using the new builder (Variant A)
        byte[] stopCmd = SmoovPacketBuilder.forControlUnit()
                .buildWriteRemoteStop32(SmoovPacketBuilder.F2_PAYLOAD_VARIANT_A);
        session.injectDriveCommand(stopCmd);

        // Should be the next request (injected commands have priority over polling)
        byte[] due = session.nextRequest(now);
        assertNotNull(due);
        assertArrayEquals(stopCmd, due);

        // Simulate ACK from drive (SRC=0x01, DST=0x04, same TID, PID=0xFF, code=0x00)
        int tid = stopCmd[1] & 0xFF;
        byte[] ack = spp(tid, 1, 4, 1, 0xFF, 0);
        assertNull(session.handleIncoming(ack, now));

        // Next should be a polling step again (error status read 0x7F/0x11)
        byte[] next = session.nextRequest(now + SmoovControlUnitSession.LOOP_STEP_INTERVAL_MS);
        assertNotNull(next);
        assertEquals(0x7F, next[4] & 0xFF);
        assertEquals(0x11, next[5] & 0xFF);
    }

    private byte[] syntheticF2() {
        return SmoovPacketBuilder.buildControlUnitPacket(
                SmoovPacketBuilder.nextControlUnitTelegramId() & 0xFF,
                (byte) 0x01, (byte) 0xF2, new byte[3]);
    }

    private void assertStatusRead(int sid, int... payload) {
        byte[] request = nextDueRequest();
        assertEquals(sid, request[4] & 0xFF);
        assertEquals(0x11, request[5] & 0xFF);
        int tid = request[1] & 0xFF;
        assertArrayEquals(spp(tid, 4, 0, sid, 0xFF, 0),
                session.handleIncoming(spp(tid, 1, 4, sid, 0x12, payload), now));
    }

    private void assertBatteryWrite() {
        byte[][] step = runStep();
        assertEquals(0x08, step[0][4] & 0xFF);
        assertEquals(0x10, step[0][5] & 0xFF);
        assertNull(step[1]);
    }

    @Test
    public void onlyOneTelegramIsInFlightAndReplyReleasesTheNext() {
        session.start(now);
        byte[] first = nextDueRequest();
        now += 5_000;
        assertNull(session.nextRequest(now));
        session.handleIncoming(driveReply(first), now);
        now += SmoovControlUnitSession.INIT_STEP_INTERVAL_MS;
        assertNotNull(session.nextRequest(now));
    }

    @Test
    public void telegramIdsWrapFrom0xFFTo0x80() {
        session.start(now);
        int previous = -1;
        for (int i = 0; i < 400; i++) {
            int tid = runStep()[0][1] & 0xFF;
            assertTrue(tid >= 0x80);
            if (previous >= 0) assertEquals(previous == 0xFF ? 0x80 : previous + 1, tid);
            previous = tid;
        }
    }

    @Test
    public void reportsBatteryFromTheSource() {
        SmoovControlUnitSession low = new SmoovControlUnitSession(() -> 140);
        low.start(now);
        byte[] request = null;
        for (int i = 0; i < 8; i++) {
            now += 300;
            request = low.nextRequest(now);
            low.handleIncoming(driveReply(request), now);
        }
        assertEquals(100, request[6] & 0xFF);
    }

    @Test
    public void tracksModeErrorAndLedStatus() {
        session.start(now);
        for (int i = 0; i < 12; i++) runStep();
        assertEquals(1, session.getSystemMode());
        assertEquals(0, session.getErrorCode());
        assertEquals(0x5500, session.getLedMask());
        assertTrue(session.consumeStatusChanged());
        assertEquals(false, session.consumeStatusChanged());
    }

    @Test
    public void countsCycleOnlyAfterLastRequestIsAcknowledged() {
        session.start(now);
        for (int i = 0; i < 11; i++) runStep();
        byte[] batteryWrite = nextDueRequest();
        assertEquals(0, session.getCompletedCycles());
        int tid = batteryWrite[1] & 0xFF;
        session.handleIncoming(spp(tid, 1, 4, 0x01, 0xFF, 0), now);
        assertEquals(0, session.getCompletedCycles());
        session.handleIncoming(driveReply(batteryWrite), now);
        assertEquals(1, session.getCompletedCycles());
        session.handleIncoming(driveReply(batteryWrite), now);
        assertEquals(1, session.getCompletedCycles());
    }

    @Test
    public void doesNotCountCycleWhenLastRequestIsRejected() {
        session.start(now);
        for (int i = 0; i < 11; i++) runStep();
        byte[] batteryWrite = nextDueRequest();
        int tid = batteryWrite[1] & 0xFF;
        session.handleIncoming(spp(tid, 1, 4, 0x08, 0xFF, 0x82), now);
        assertEquals(SmoovControlUnitSession.State.FAILED, session.getState());
        assertEquals(0, session.getCompletedCycles());
    }

    @Test
    public void failsWhenTheDriveDoesNotAnswerInTime() {
        session.start(now);
        nextDueRequest();
        assertEquals(false, session.checkTimeout(now + SmoovControlUnitSession.RESPONSE_TIMEOUT_MS));
        assertTrue(session.checkTimeout(now + SmoovControlUnitSession.RESPONSE_TIMEOUT_MS + 1));
        assertEquals(SmoovControlUnitSession.State.FAILED, session.getState());
        assertNull(session.nextRequest(now + 10_000));
    }

    @Test
    public void nackEndsTheSessionAndStopsFurtherRequests() {
        session.start(now);
        byte[] request = nextDueRequest();
        byte[] nack = spp(request[1] & 0xFF, 1, 4, request[4] & 0xFF, 0xFF, 0x82);
        assertNull(session.handleIncoming(nack, now));
        assertEquals(SmoovControlUnitSession.State.FAILED, session.getState());
        assertNull(session.nextRequest(now + 10_000));
    }

    @Test
    public void ignoresPacketsNotAddressedToTheRemote() {
        session.start(now);
        byte[] request = nextDueRequest();
        byte[] foreign = spp(request[1] & 0xFF, 1, 5, request[4] & 0xFF, 0x12, 1);
        assertNull(session.handleIncoming(foreign, now));
        assertEquals(SmoovControlUnitSession.State.RUNNING, session.getState());
        assertNull(session.handleIncoming(new byte[] {1, 2, 3}, now));
    }

    @Test
    public void ignoresWrongServiceWrongPidAndUnrelatedNack() {
        session.start(now);
        byte[] request = nextDueRequest();
        int tid = request[1] & 0xFF;
        assertNull(session.handleIncoming(spp(tid, 1, 4, 0x7F, 0xFF, 0), now));
        assertNotNull(session.consumeIgnoredResponse());
        assertNull(session.handleIncoming(spp(tid, 1, 4, 0x01, 0x12, 1), now));
        assertNotNull(session.consumeIgnoredResponse());
        assertNull(session.handleIncoming(spp(tid + 1, 1, 4, 0x7F, 0xFF, 0x82), now));
        assertNotNull(session.consumeIgnoredResponse());
        assertEquals(SmoovControlUnitSession.State.RUNNING, session.getState());
        assertNull(session.nextRequest(now + 1000));
        assertNull(session.handleIncoming(driveReply(request), now));
        assertNotNull(session.nextRequest(now + 1000));
    }

    @Test
    public void ignoresUnsolicitedStatusAndInvalidAckLength() {
        session.start(now);
        byte[] request = nextDueRequest();
        int tid = request[1] & 0xFF;
        assertNull(session.handleIncoming(spp(tid + 1, 1, 4, 0x7F, 0x12, 0), now));
        assertNotNull(session.consumeIgnoredResponse());
        assertEquals(-1, session.getErrorCode());
        assertNull(session.handleIncoming(spp(tid, 1, 4, 0x01, 0xFF, 0, 0), now));
        assertNotNull(session.consumeIgnoredResponse());
        assertNull(session.nextRequest(now + 1000));
    }

    @Test
    public void requiresMatchingStatusAndLengthForReads() {
        session.start(now);
        byte[] write = nextDueRequest();
        session.handleIncoming(driveReply(write), now);
        byte[] read = nextDueRequest();
        int tid = read[1] & 0xFF;
        assertNull(session.handleIncoming(spp(tid, 1, 4, 0x7F, 0xFF, 0), now));
        assertNotNull(session.consumeIgnoredResponse());
        assertNull(session.handleIncoming(spp(tid, 1, 4, 0x7F, 0x12), now));
        assertNotNull(session.consumeIgnoredResponse());
        assertEquals(-1, session.getErrorCode());
        assertNull(session.nextRequest(now + 1000));
        assertNotNull(session.handleIncoming(driveReply(read), now));
        assertEquals(0, session.getErrorCode());
    }

    @Test
    public void matchingReadNackStillFailsTheSession() {
        session.start(now);
        byte[] write = nextDueRequest();
        session.handleIncoming(driveReply(write), now);
        byte[] read = nextDueRequest();
        assertNull(session.handleIncoming(spp(read[1] & 0xFF, 1, 4, 0x7F, 0xFF, 0x82), now));
        assertEquals(SmoovControlUnitSession.State.FAILED, session.getState());
    }

    @Test
    public void duplicateStatusDoesNotChangeValuesOrAcknowledgeTwice() {
        session.start(now);
        byte[] write = nextDueRequest();
        session.handleIncoming(driveReply(write), now);
        byte[] read = nextDueRequest();
        byte[] response = driveReply(read);
        assertNotNull(session.handleIncoming(response, now));
        assertNull(session.handleIncoming(response, now));
        assertNotNull(session.consumeIgnoredResponse());
        assertEquals(0, session.getErrorCode());
    }

    @Test
    public void stopEndsTheSessionWithoutFurtherRequests() {
        session.start(now);
        nextDueRequest();
        session.stop();
        assertEquals(SmoovControlUnitSession.State.STOPPED, session.getState());
        assertNull(session.nextRequest(now + 10_000));
    }
}
