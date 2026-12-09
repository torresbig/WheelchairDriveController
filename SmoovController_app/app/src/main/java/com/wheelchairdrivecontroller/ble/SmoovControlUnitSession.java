package com.wheelchairdrivecontroller.ble;

import com.wheelchairdrivecontroller.crypto.SmoovPacketBuilder;
import com.wheelchairdrivecontroller.crypto.SmoovProtocol;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Control-unit session on endpoint 32, reproduced from the captured traffic of the real remote.
 *
 * <p>After the key hand-over (SID 0x18) the remote does not fall silent. It announces its identity,
 * then polls the drive in a loop and acknowledges every reply of the drive. This class is the
 * platform independent state machine for that behaviour: it decides which packet is due, tracks the
 * pending telegram, answers replies with ACKs and detects timeouts or NACKs. It sends nothing itself
 * and never produces driving or speed commands.
 *
 * <p>All packets are plain SPP packets (SRC=0x04, DST=0x00); the caller encrypts them with the
 * power-unit AES key and writes them to endpoint 32. Not thread safe; use from one thread.
 */
public final class SmoovControlUnitSession {

    /** Supplies the battery level (0..100) reported to the drive as control-unit charge. */
    public interface BatterySource {
        int percent();
    }

    public enum State { IDLE, RUNNING, STOPPED, FAILED }

    public static final int RESPONSE_TIMEOUT_MS = 3000;
    public static final int INIT_STEP_INTERVAL_MS = 200;
    public static final int LOOP_STEP_INTERVAL_MS = 300;
    public static final int CAPTURED_F2_ACK_GAP_MS = 25;
    // At least the shortest observed write-to-write gap, measured again after the ACK.
    public static final int SPEED_ACK_GAP_MS = 125;
    private static final int MAX_QUEUED_SPEED_COMMANDS = 8;
    private static final int MAX_CONSECUTIVE_SPEED_COMMANDS = 4;
    // The probe/ACK handshake uses telegram ID 0x80; the real remote continues with 0x81.
    private static final int FIRST_TELEGRAM_ID = 0x81;

    private static final byte SID_DRIVE = SmoovProtocol.SERVICE_ID_DRIVE_CTRL;
    private static final byte SID_LED = 0x05;
    private static final byte SID_BATTERY = SmoovProtocol.SERVICE_ID_BAT_MGMT;
    private static final byte SID_VERSION = 0x0A;
    private static final byte SID_ERROR = SmoovProtocol.SERVICE_ID_ERROR;
    private static final byte PID_WRITE = 0x10; // drive mode and battery level use the same PID
    private static final byte PID_READ = 0x11;
    private static final byte PID_STATUS = 0x12;
    private static final byte PID_WRITE_SW_VERSION = 0x20;
    private static final byte PID_WRITE_HW_VERSION = 0x40;
    private static final byte PID_WRITE_SERIAL = 0x50;
    private static final byte MODE_ON = SmoovProtocol.CONTROL_UNIT_MODE_ON;

    private static final class Step {
        final byte sid;
        final byte pid;
        final byte[] payload;
        final boolean batteryPayload;

        Step(byte sid, byte pid, byte[] payload, boolean batteryPayload) {
            this.sid = sid;
            this.pid = pid;
            this.payload = payload;
            this.batteryPayload = batteryPayload;
        }
    }

    private static final class InjectedCommand {
        final byte[] packet;
        final long ackGapMs;
        final boolean repeatedSpeed;

        InjectedCommand(byte[] packet, long ackGapMs, boolean repeatedSpeed) {
            this.packet = packet;
            this.ackGapMs = ackGapMs;
            this.repeatedSpeed = repeatedSpeed;
        }
    }

    private static Step fixed(byte sid, byte pid, byte... payload) {
        return new Step(sid, pid, payload, false);
    }

    private static final Step[] INIT_STEPS = {
            fixed(SID_DRIVE, PID_WRITE, MODE_ON),
            fixed(SID_ERROR, PID_READ),
            fixed(SID_VERSION, PID_WRITE_HW_VERSION, SmoovControlUnitIdentity.HW_VERSION),
            fixed(SID_DRIVE, PID_READ),
            fixed(SID_VERSION, PID_WRITE_SW_VERSION, SmoovControlUnitIdentity.SW_VERSION),
            fixed(SID_LED, PID_READ),
            fixed(SID_VERSION, PID_WRITE_SERIAL, SmoovControlUnitIdentity.SERIAL),
            new Step(SID_BATTERY, PID_WRITE, null, true),
    };

    private static final Step[] LOOP_STEPS = {
            fixed(SID_ERROR, PID_READ),
            fixed(SID_DRIVE, PID_READ),
            fixed(SID_LED, PID_READ),
            new Step(SID_BATTERY, PID_WRITE, null, true),
    };

    private final BatterySource battery;
    private State state = State.IDLE;
    private boolean inInit = true;
    private int stepIndex;
    private int pendingTelegramId = -1;
    private Step pendingStep;
    private long pendingSentAt;
    private long nextSendAt;
    private boolean pendingInjectedCommand;
    private boolean pendingSpeedCommand;
    private boolean pendingRepeatedSpeed;
    private int consecutiveSpeedCommands;
    private long pendingInjectedAckGapMs = LOOP_STEP_INTERVAL_MS;
    private int completedCycles;
    private volatile int systemMode = -1;
    private volatile long modeRevision;
    private int errorCode = -1;
    private int ledMask = -1;
    private String failureReason;
    private String ignoredResponse;
    private boolean statusChanged;

    // Queue for injected drive commands (sent between polling steps)
    private final Deque<InjectedCommand> injectedCommands = new ArrayDeque<>();

    public SmoovControlUnitSession(BatterySource battery) {
        this.battery = battery;
    }

    /** Begins the session; the first request becomes due after one init interval. */
    public void start(long nowMs) {
        state = State.RUNNING;
        SmoovPacketBuilder.resetControlUnitTelegramId(FIRST_TELEGRAM_ID);
        inInit = true;
        stepIndex = 0;
        pendingTelegramId = -1;
        pendingStep = null;
        pendingInjectedCommand = false;
        pendingSpeedCommand = false;
        pendingRepeatedSpeed = false;
        consecutiveSpeedCommands = 0;
        pendingInjectedAckGapMs = LOOP_STEP_INTERVAL_MS;
        nextSendAt = nowMs + INIT_STEP_INTERVAL_MS;
        completedCycles = 0;
        synchronized (this) {
            systemMode = -1;
            modeRevision++;
        }
        errorCode = -1;
        ledMask = -1;
        failureReason = null;
        ignoredResponse = null;
        statusChanged = true;
    }

    public void stop() {
        if (state == State.RUNNING) state = State.STOPPED;
        pendingTelegramId = -1;
        pendingStep = null;
        pendingInjectedCommand = false;
        pendingSpeedCommand = false;
        pendingRepeatedSpeed = false;
        pendingInjectedAckGapMs = LOOP_STEP_INTERVAL_MS;
        injectedCommands.clear();
        statusChanged = true;
    }

    /**
     * Inject a drive command to be sent before the next polling step.
     * The command should be a complete SPP packet (with protocol ID) using
     * the control-unit header (SRC=0x04, DST=0x00).
     */
    public void injectDriveCommand(byte[] sppPacket) {
        injectDriveCommand(sppPacket, LOOP_STEP_INTERVAL_MS);
    }

    public void injectDriveCommand(byte[] sppPacket, long ackGapMs) {
        injectDriveCommand(sppPacket, ackGapMs, false);
    }

    public void injectDriveCommand(byte[] sppPacket, long ackGapMs, boolean repeatedSpeed) {
        if (ackGapMs < 0) {
            throw new IllegalArgumentException("ACK gap must not be negative");
        }
        if (state == State.RUNNING && sppPacket != null
                && sppPacket.length >= SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT
                && sppPacket[SmoovProtocol.POS_PROTOCOL_ID] == SmoovProtocol.PROTOCOL_ID_STANDARD
                && sppPacket[SmoovProtocol.POS_SOURCE_ID] == SmoovProtocol.SRC_ID_ECS
                && sppPacket[SmoovProtocol.POS_DEST_ID] == SmoovProtocol.DEST_ID_REMOTE_TRAFFIC) {
            injectedCommands.add(new InjectedCommand(sppPacket.clone(), ackGapMs, repeatedSpeed));
        }
    }

    private static boolean isSpeedCommand(InjectedCommand command) {
        return command.packet[SmoovProtocol.POS_SERVICE_ID] == SID_DRIVE
                && command.packet[SmoovProtocol.POS_PARAM_ID] == SmoovProtocol.PID_REMOTE_SPEED_STEP;
    }

    public boolean canQueueSpeedCommand() {
        int count = 0;
        for (InjectedCommand command : injectedCommands) {
            if (isSpeedCommand(command)) count++;
        }
        return count < MAX_QUEUED_SPEED_COMMANDS;
    }

    public boolean hasQueuedSpeedCommand() {
        for (InjectedCommand command : injectedCommands) {
            if (isSpeedCommand(command)) return true;
        }
        return false;
    }

    public List<Integer> cancelQueuedSpeedCommands(boolean repeatedOnly) {
        List<Integer> telegramIds = new ArrayList<>();
        Iterator<InjectedCommand> iterator = injectedCommands.iterator();
        while (iterator.hasNext()) {
            InjectedCommand command = iterator.next();
            if (isSpeedCommand(command) && (!repeatedOnly || command.repeatedSpeed)) {
                telegramIds.add(command.packet[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF);
                iterator.remove();
            }
        }
        return telegramIds;
    }

    public List<Integer> cancelQueuedWakeCommands() {
        List<Integer> telegramIds = new ArrayList<>();
        Iterator<InjectedCommand> iterator = injectedCommands.iterator();
        while (iterator.hasNext()) {
            InjectedCommand command = iterator.next();
            if (command.packet[SmoovProtocol.POS_SERVICE_ID] == SID_DRIVE
                    && command.packet[SmoovProtocol.POS_PARAM_ID] == PID_WRITE) {
                telegramIds.add(command.packet[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF);
                iterator.remove();
            }
        }
        return telegramIds;
    }

    public int pendingSpeedTelegramId(boolean repeatedOnly) {
        return pendingSpeedCommand && (!repeatedOnly || pendingRepeatedSpeed)
                ? pendingTelegramId : -1;
    }

    public void cancelPendingSpeedCommand(long nowMs) {
        if (!pendingSpeedCommand) return;
        pendingTelegramId = -1;
        pendingStep = null;
        pendingInjectedCommand = false;
        pendingSpeedCommand = false;
        pendingRepeatedSpeed = false;
        pendingInjectedAckGapMs = LOOP_STEP_INTERVAL_MS;
        nextSendAt = nowMs;
    }

    /** Returns true if there are pending injected commands. */
    public boolean hasInjectedCommands() {
        return !injectedCommands.isEmpty();
    }

    /**
     * Returns the next plain SPP request if one is due, otherwise null. At most one telegram is in
     * flight; the next request only follows after its reply or ACK.
     * Injected drive commands have priority, but polling cannot be starved by speed steps.
     */
    public byte[] nextRequest(long nowMs) {
        if (state != State.RUNNING || pendingTelegramId >= 0 || nowMs < nextSendAt) return null;

        // Priority 1: injected drive commands (from API)
        if (!injectedCommands.isEmpty()
                && (!isSpeedCommand(injectedCommands.peek())
                    || consecutiveSpeedCommands < MAX_CONSECUTIVE_SPEED_COMMANDS)) {
            InjectedCommand injected = injectedCommands.poll();
            byte[] packet = injected.packet;
            pendingTelegramId = packet[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
            pendingStep = new Step(packet[SmoovProtocol.POS_SERVICE_ID],
                    packet[SmoovProtocol.POS_PARAM_ID], null, false);
            pendingInjectedCommand = true;
            pendingSpeedCommand = isSpeedCommand(injected);
            pendingRepeatedSpeed = injected.repeatedSpeed;
            consecutiveSpeedCommands = pendingSpeedCommand ? consecutiveSpeedCommands + 1 : 0;
            pendingInjectedAckGapMs = injected.ackGapMs;
            pendingSentAt = nowMs;
            nextSendAt = nowMs + pendingInjectedAckGapMs;
            return packet;
        }

        // Priority 2: normal polling steps (init or loop)
        Step step = inInit ? INIT_STEPS[stepIndex] : LOOP_STEPS[stepIndex];
        consecutiveSpeedCommands = 0;
        int telegramId = SmoovPacketBuilder.nextControlUnitTelegramId() & 0xFF;
        pendingTelegramId = telegramId;
        pendingStep = step;
        pendingInjectedCommand = false;
        pendingSpeedCommand = false;
        pendingRepeatedSpeed = false;
        pendingSentAt = nowMs;
        nextSendAt = nowMs + (inInit ? INIT_STEP_INTERVAL_MS : LOOP_STEP_INTERVAL_MS);
        byte[] payload = step.batteryPayload
                ? new byte[] {(byte) Math.max(0, Math.min(100, battery.percent()))}
                : step.payload;
        return SmoovPacketBuilder.buildControlUnitPacket(telegramId, step.sid, step.pid, payload);
    }

    private void advanceStep() {
        int length = inInit ? INIT_STEPS.length : LOOP_STEPS.length;
        stepIndex++;
        if (stepIndex < length) return;
        stepIndex = 0;
        if (inInit) {
            inInit = false;
        } else {
            completedCycles++;
            statusChanged = true;
        }
    }

    /**
     * Processes a decrypted SPP packet from the drive. Returns the ACK packet to send for a reply, or
     * null if nothing has to be sent. A matching NACK ends the session.
     */
    public byte[] handleIncoming(byte[] spp, long nowMs) {
        if (state != State.RUNNING || spp == null || spp.length < SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT
                || spp[SmoovProtocol.POS_PROTOCOL_ID] != SmoovProtocol.PROTOCOL_ID_STANDARD
                || spp[SmoovProtocol.POS_SOURCE_ID] != SmoovProtocol.DEST_ID_SMOOV
                || spp[SmoovProtocol.POS_DEST_ID] != SmoovProtocol.SRC_ID_ECS) {
            return null;
        }
        int telegramId = spp[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF;
        byte sid = spp[SmoovProtocol.POS_SERVICE_ID];
        byte pid = spp[SmoovProtocol.POS_PARAM_ID];
        int payloadLength = spp.length - SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT;

        if (pendingStep == null || telegramId != pendingTelegramId || sid != pendingStep.sid) {
            ignoredResponse = String.format(Locale.ROOT,
                    "Nicht korrelierte Antwort SID 0x%02X PID 0x%02X TID 0x%02X ignoriert",
                    sid & 0xFF, pid & 0xFF, telegramId);
            return null;
        }
        if (pid == SmoovProtocol.PID_ACKNOWLEDGE) {
            if (payloadLength != 1) {
                ignoredResponse = "ACK/NACK mit ungültiger Nutzdatenlänge ignoriert";
                return null;
            }
            int code = spp[SmoovProtocol.POS_PAYLOAD] & 0xFF;
            if (code != (SmoovProtocol.ACK & 0xFF)) {
                fail(String.format(Locale.ROOT, "Antrieb antwortet mit NACK/Code 0x%02X (SID 0x%02X, TID 0x%02X)",
                        code & 0xFF, sid & 0xFF, telegramId));
            } else if (pendingInjectedCommand) {
                pendingTelegramId = -1;
                pendingStep = null;
                pendingInjectedCommand = false;
                pendingSpeedCommand = false;
                pendingRepeatedSpeed = false;
                nextSendAt = nowMs + pendingInjectedAckGapMs;
                pendingInjectedAckGapMs = LOOP_STEP_INTERVAL_MS;
            } else if (pendingStep.pid != PID_READ) {
                pendingTelegramId = -1;
                pendingStep = null;
                advanceStep();
            } else {
                ignoredResponse = "ACK statt erwarteter Statusantwort ignoriert";
            }
            return null;
        }

        int expectedLength = sid == SID_LED ? 2 : 1;
        if (pendingStep.pid != PID_READ || pid != PID_STATUS || payloadLength != expectedLength) {
            ignoredResponse = String.format(Locale.ROOT,
                    "Unerwartete Antwort SID 0x%02X PID 0x%02X Länge %d ignoriert",
                    sid & 0xFF, pid & 0xFF, payloadLength);
            return null;
        }
        if (pid == PID_STATUS) {
            int value = spp[SmoovProtocol.POS_PAYLOAD] & 0xFF;
            if (sid == SID_DRIVE) {
                updateMode(value);
            } else if (sid == SID_ERROR) {
                updateError(value);
            } else if (sid == SID_LED) {
                int mask = (value << 8) | (spp[SmoovProtocol.POS_PAYLOAD + 1] & 0xFF);
                if (mask != ledMask) {
                    ledMask = mask;
                    statusChanged = true;
                }
            }
        }
        pendingTelegramId = -1;
        pendingStep = null;
        pendingInjectedCommand = false;
        pendingSpeedCommand = false;
        pendingRepeatedSpeed = false;
        advanceStep();
        return SmoovPacketBuilder.buildControlUnitAck(telegramId, sid);
    }

    private synchronized void updateMode(int value) {
        if (value != systemMode) {
            systemMode = value;
            modeRevision++;
            statusChanged = true;
        }
    }

    private void updateError(int value) {
        if (value != errorCode) {
            errorCode = value;
            statusChanged = true;
        }
    }

    /** Fails the session if the pending telegram was not answered in time. */
    public boolean checkTimeout(long nowMs) {
        if (state == State.RUNNING && pendingTelegramId >= 0
                && nowMs - pendingSentAt > RESPONSE_TIMEOUT_MS) {
            fail(String.format(Locale.ROOT, "Keine Antwort auf TID 0x%02X innerhalb %d ms",
                    pendingTelegramId, RESPONSE_TIMEOUT_MS));
            return true;
        }
        return false;
    }

    private void fail(String reason) {
        state = State.FAILED;
        failureReason = reason;
        pendingTelegramId = -1;
        pendingStep = null;
        pendingInjectedCommand = false;
        pendingSpeedCommand = false;
        pendingRepeatedSpeed = false;
        pendingInjectedAckGapMs = LOOP_STEP_INTERVAL_MS;
        statusChanged = true;
    }

    public String consumeIgnoredResponse() {
        String result = ignoredResponse;
        ignoredResponse = null;
        return result;
    }

    /** True once after the visible status changed (cycle completed, mode/error/LED changed). */
    public boolean consumeStatusChanged() {
        boolean changed = statusChanged;
        statusChanged = false;
        return changed;
    }

    public State getState() { return state; }
    public String getFailureReason() { return failureReason; }
    public int getCompletedCycles() { return completedCycles; }
    public int getSystemMode() { return systemMode; }
    public long getModeRevision() { return modeRevision; }
    public boolean isStandby() {
        return systemMode == (SmoovProtocol.CONTROL_UNIT_MODE_STANDBY & 0xFF);
    }
    public int getErrorCode() { return errorCode; }
    public int getLedMask() { return ledMask; }

    public String describe() {
        String mode = systemMode < 0 ? "?" : String.valueOf(systemMode);
        String error = errorCode < 0 ? "?" : "B" + errorCode;
        String leds = ledMask < 0 ? "?" : String.format(Locale.ROOT, "0x%04X", ledMask);
        return String.format(Locale.ROOT, "Zyklen=%d, Modus=%s, Fehlercode=%s, LED-Maske=%s",
                completedCycles, mode, error, leds);
    }
}
