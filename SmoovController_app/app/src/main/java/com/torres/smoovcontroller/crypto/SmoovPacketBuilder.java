package com.torres.smoovcontroller.crypto;

import java.nio.ByteBuffer;

/**
 * Builds SMOOV SPP packets (decrypted payload format) based on official app protocol.
 *
 * <p>SPP Packet format:
 * <pre>
 *   +----------+----------+--------+--------+----------+----------+------------+
 *   | Proto ID | Telegram | Source | Dest   | Service  | Param    | Payload    |
 *   |   (1)    |   ID (1) | ID (1) | ID (1) |  ID (1)  |  ID (1)  | (variable) |
 *   +----------+----------+--------+--------+----------+----------+------------+
 * </pre>
 */
public final class SmoovPacketBuilder {

    // Shared telegram ID counter for all 32-endpoint (Control Unit) packets
    private static int controlUnitTelegramId = SmoovProtocol.DEFAULT_TELEGRAM_ID & 0xFF;

    private int telegramId;
    private final byte destId;
    private final byte srcId;
    private final boolean isControlUnit;

    public SmoovPacketBuilder() {
        this(SmoovProtocol.SRC_ID_SMARTPHONE, SmoovProtocol.DEST_ID_SMOOV, false);
    }

    public SmoovPacketBuilder(byte destId) {
        this(SmoovProtocol.SRC_ID_SMARTPHONE, destId, false);
    }

    /** Builder for 32-endpoint (Control Unit) traffic: SRC=0x04 (ECS/Remote), DST=0x00 */
    public static SmoovPacketBuilder forControlUnit() {
        return new SmoovPacketBuilder(SmoovProtocol.SRC_ID_ECS, SmoovProtocol.DEST_ID_REMOTE_TRAFFIC, true);
    }

    private SmoovPacketBuilder(byte srcId, byte destId, boolean isControlUnit) {
        this.srcId = srcId;
        this.destId = destId;
        this.isControlUnit = isControlUnit;
        if (isControlUnit) {
            this.telegramId = controlUnitTelegramId;
        } else {
            this.telegramId = SmoovProtocol.DEFAULT_TELEGRAM_ID & 0xFF;
        }
    }

    public static synchronized void resetControlUnitTelegramId() {
        controlUnitTelegramId = SmoovProtocol.DEFAULT_TELEGRAM_ID & 0xFF;
    }

    public static synchronized void resetControlUnitTelegramId(int firstTelegramId) {
        if (firstTelegramId < 0x80 || firstTelegramId > 0xFF) {
            throw new IllegalArgumentException("Control-unit telegram ID must be in 0x80..0xFF");
        }
        controlUnitTelegramId = firstTelegramId;
    }

    public static synchronized byte nextControlUnitTelegramId() {
        int currentId = controlUnitTelegramId;
        controlUnitTelegramId = (controlUnitTelegramId + 1) & 0xFF;
        if (controlUnitTelegramId < 0x80) {
            controlUnitTelegramId = 0x80;
        }
        return (byte) currentId;
    }

    public void resetTelegramId() {
        if (isControlUnit) {
            controlUnitTelegramId = SmoovProtocol.DEFAULT_TELEGRAM_ID & 0xFF;
            this.telegramId = controlUnitTelegramId;
        } else {
            this.telegramId = SmoovProtocol.DEFAULT_TELEGRAM_ID & 0xFF;
        }
    }

    /**
     * Get next telegram ID and increment (wraps at 255, stays in 0x80..0xFF range).
     */
    public byte nextTelegramId() {
        int currentId;
        if (isControlUnit) {
            return nextControlUnitTelegramId();
        } else {
            currentId = this.telegramId;
            this.telegramId = (this.telegramId + 1) & 0xFF;
            if (this.telegramId < 0x80) {
                this.telegramId = 0x80;
            }
        }
        return (byte) currentId;
    }

    /**
     * Build a basic SPP packet (WITH protocol ID, used when AES is active).
     * Format: [ProtoID=1][TelegramID][Source][Dest][Service][Param][Payload...]
     */
    public byte[] buildPacket(byte serviceId, byte paramId, byte[] payload) {
        byte[] p = payload != null ? payload : new byte[0];
        ByteBuffer buf = ByteBuffer.allocate(SmoovProtocol.MIN_SPP_PACKET_SIZE + p.length);
        buf.put(SmoovProtocol.PROTOCOL_ID_STANDARD);
        buf.put(nextTelegramId());
        buf.put(srcId);
        buf.put(destId);
        buf.put(serviceId);
        buf.put(paramId);
        buf.put(p);
        return buf.array();
    }

    public byte[] buildReadObservedCurrentSystemValues() {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL,
                SmoovProtocol.PID_READ_CURRENT_SYSTEM_VALUES, null);
    }

    /**
     * Build a basic SPP packet WITHOUT protocol ID (used during pairing, before AES is active).
     * Format: [TelegramID][Source][Dest][Service][Param][Payload...]
     * Matches DatagramPacket constructor with useProtID=false.
     */
    public byte[] buildPacketWithoutProtocolId(byte serviceId, byte paramId, byte[] payload) {
        byte[] p = payload != null ? payload : new byte[0];
        ByteBuffer buf = ByteBuffer.allocate(SmoovProtocol.MIN_SPP_PACKET_SIZE_NO_PROT + p.length);
        buf.put(nextTelegramId());
        buf.put(srcId);
        buf.put(destId);
        buf.put(serviceId);
        buf.put(paramId);
        buf.put(p);
        return buf.array();
    }

    // ---- System Commands (SID=0x00) ----

    /**
     * Build WRITE_SYSTEM_MODE packet.
     * @param mode SYSTEM_MODE_OFF(0), STANDBY(1), ACTIVE(2), ERROR(3)
     */
    public byte[] buildWriteSystemMode(byte mode) {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_SYSTEM_MODE, new byte[]{mode});
    }

    public byte[] buildReadSystemMode() {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_SYSTEM_MODE, null);
    }

    public byte[] buildWriteFactoryReset() {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_FACTORY_RESET, null);
    }

    public byte[] buildWriteSoftwareReset() {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_SOFTWARE_RESET, null);
    }

    public byte[] buildWritePairingStart() {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_PAIRING_START, null);
    }

    /**
     * Build the INTENDED_DISCONNECT arbitration packet.
     * <p>
     * Sent BEFORE dropping a BLE/RFCOMM connection so the SMOOV knows the disconnect was
     * intentional. Mirrors the original app's {@code buildAnnounceDisconnectPacket}, which
     * builds {@code DatagramPacket(tid, dst, SID=0 (ARBITRATION), PID=0x10)} with NO payload.
     * <p>
     * Without this announcement the SMOOV interprets the lost link as an unintended failure
     * and reports an error status instead of a clean disconnect.
     * <p>
     * NOTE: This uses SID=0x00/PID=0x10 — the same header bytes as WRITE_SYSTEM_MODE, but
     * distinguished by the ABSENCE of a payload (0 bytes vs 1 mode byte). The device dispatches
     * on payload length.
     */
    public byte[] buildAnnounceDisconnect() {
        return buildPacket(SmoovProtocol.SERVICE_ID_ARBITRATION, SmoovProtocol.PID_INTENDED_DISCONNECT, null);
    }

    // ---- Pairing Commands (from APK decompilation) ----

    /**
     * Build START_PAIRING_PROCESS packet.
     * Uses SID=1 (DRIVE_CTRL), PID=0xC0 (-64 signed), no payload.
     * Triggers the SMOOV to enter pairing mode and expect an encryption key.
     */
    public byte[] buildStartPairingProcessPacket() {
        return buildPacketWithoutProtocolId(SmoovProtocol.SERVICE_ID_DRIVE_CTRL,
                SmoovProtocol.PID_START_PAIRING_PROCESS, null);
    }

    /**
     * Build READ_PAIRING_PROCESS_STATE packet.
     * Uses SID=1 (DRIVE_CTRL), PID=0xC1 (-63 signed), no payload.
     * Response payload[0] = state: 0=NOT_IN_PROGRESS, 1=IN_PROGRESS, 2=CONFIRMED, 3=TIMEOUT
     */
    public byte[] buildReadPairingProcessStatePacket() {
        return buildPacketWithoutProtocolId(SmoovProtocol.SERVICE_ID_DRIVE_CTRL,
                SmoovProtocol.PID_READ_PAIRING_PROCESS_STATE, null);
    }

    public byte[] buildReadPairingProcessStatePacketAes() {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL,
                SmoovProtocol.PID_READ_PAIRING_PROCESS_STATE, null);
    }

    public static byte[] buildObservedControlUnitPairingProbe() {
        return buildControlUnitPacket(0x80, SmoovProtocol.SERVICE_ID_PAIRING, (byte) 0x11, null);
    }

    /**
     * Packet as the real remote (SRC=0x04, DST=0x00) sends it to endpoint 32.
     */
    public static byte[] buildControlUnitPacket(int telegramId, byte serviceId, byte paramId, byte[] payload) {
        byte[] p = payload != null ? payload : new byte[0];
        ByteBuffer buf = ByteBuffer.allocate(SmoovProtocol.MIN_SPP_PACKET_SIZE + p.length);
        buf.put(SmoovProtocol.PROTOCOL_ID_STANDARD);
        buf.put((byte) telegramId);
        buf.put(SmoovProtocol.SRC_ID_ECS);
        buf.put(SmoovProtocol.DEST_ID_REMOTE_TRAFFIC);
        buf.put(serviceId);
        buf.put(paramId);
        buf.put(p);
        return buf.array();
    }

    /** Generic ACK (code 0) for a reply of the drive; same telegram and service ID as the reply. */
    public static byte[] buildControlUnitAck(int telegramId, byte serviceId) {
        return buildControlUnitPacket(telegramId, serviceId, SmoovProtocol.PID_ACKNOWLEDGE,
                new byte[] {SmoovProtocol.ACK});
    }

    public static byte[] buildObservedControlEndpointAck(byte[] response) {
        if (response == null || response.length != SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT + 16) {
            return null;
        }
        if (response[SmoovProtocol.POS_PROTOCOL_ID] != SmoovProtocol.PROTOCOL_ID_STANDARD
                || response[SmoovProtocol.POS_TELEGRAM_ID] != (byte) 0x80
                || response[SmoovProtocol.POS_SOURCE_ID] != SmoovProtocol.DEST_ID_SMOOV
                || response[SmoovProtocol.POS_DEST_ID] != SmoovProtocol.SRC_ID_ECS
                || response[SmoovProtocol.POS_SERVICE_ID] != SmoovProtocol.SERVICE_ID_PAIRING
                || response[SmoovProtocol.POS_PARAM_ID]
                        != SmoovProtocol.PID_CONTROL_ENDPOINT_PROBE_RESPONSE) {
            return null;
        }
        return buildControlUnitAck(response[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF,
                SmoovProtocol.SERVICE_ID_PAIRING);
    }

    /**
     * Legacy Classic SPP battery read (without the protocol-ID byte).
     * The older protocol uses SID=8/PID=17 for the SOC request.
     */
    public byte[] buildClassicReadSocPacket() {
        return buildPacketWithoutProtocolId((byte) 0x08, (byte) 0x11, null);
    }

    /**
     * Build WRITE_CONTROL_UNIT_ENCRYPTION_KEY packet.
     * Uses SID=24 (PAIRING), PID=16, payload = [KeyOwner.CU (0x00), 16-byte AES key...].
     * This command is sent over the already-active AES communication channel.
     */
    public byte[] buildWriteControlUnitEncryptionKeyPacket(byte[] key) {
        if (key == null || key.length != 16) {
            throw new IllegalArgumentException("AES key must be 16 bytes");
        }
        byte[] payload = new byte[1 + key.length];
        payload[0] = SmoovProtocol.KEY_OWNER_CONTROL_UNIT;
        System.arraycopy(key, 0, payload, 1, key.length);
        return buildPacket(SmoovProtocol.SERVICE_ID_PAIRING,
                SmoovProtocol.PID_PAIRING_PROCESS, payload);
    }

    public byte[] buildWriteDisconnect() {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_DISCONNECT, null);
    }

    public byte[] buildWriteAutoSpeedState(byte state) {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_AUTO_SPEED_STATE, new byte[]{state});
    }

    public byte[] buildReadAutoSpeedState() {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_AUTO_SPEED_STATE, null);
    }

    public byte[] buildReadStandbySwitchoffTime() {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_STANDBY_SWITCHOFF_TIME, null);
    }

    // ---- Drive Control Commands (SID=0x01) ----

    /**
     * Build WRITE_DRIVE_PROFILE packet.
     * @param profile DRIVE_PROFILE_ECO(0), TOUR(1), SPORT(2), MY(3)
     */
    public byte[] buildWriteDriveProfile(byte profile) {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, SmoovProtocol.PID_DRIVE_PROFILE, new byte[]{profile});
    }

    public byte[] buildReadDriveProfile() {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, SmoovProtocol.PID_DRIVE_PROFILE, null);
    }

    /**
     * Build WRITE_REMOTE_SPEED packet.
     * @param speedMmPerSec signed 16-bit: positive = forward, negative = reverse, in mm/s.
     * Valid range: -3000..+6000 (per app)
     */
    public byte[] buildWriteRemoteSpeed(int speedMmPerSec) {
        // Clamp to signed 16-bit range
        int clamped = Math.max(-32768, Math.min(32767, speedMmPerSec));
        ByteBuffer buf = ByteBuffer.allocate(2);
        buf.order(java.nio.ByteOrder.BIG_ENDIAN);
        buf.putShort((short) clamped);
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, SmoovProtocol.PID_REMOTE_SPEED, buf.array());
    }

    /**
     * Build WRITE_ASSIST_LEVEL packet.
     * @param level ASSIST_LEVEL_OFF(0), ECO(1), TOUR(2), SPORT(3)
     */
    public byte[] buildWriteAssistLevel(byte level) {
        if (level < 0 || level > 3) {
            throw new IllegalArgumentException("Assist level must be 0, 1, 2, or 3");
        }
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, SmoovProtocol.PID_ASSIST_LEVEL, new byte[]{level});
    }

    public byte[] buildWriteSpeedPreselectionCu(float kmh) {
        // Convert km/h * 10 to byte (0.1 km/h steps)
        int val = Math.round(kmh * 10);
        val = Math.max(1, Math.min(10, val)); // 0.1..1.0 km/h
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, SmoovProtocol.PID_SPEED_PRESELECTION_CU, new byte[]{(byte) val});
    }

    public byte[] buildReadErrorCode() {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, SmoovProtocol.PID_DRIVE_ERROR_CODE, null);
    }

    /** Read of the general error status (SID 0x7F, PID 0x11) as polled by the real remote; the reply is PID 0x12. */
    public byte[] buildReadGeneralErrorStatus() {
        return buildPacket(SmoovProtocol.SERVICE_ID_ERROR, SmoovProtocol.PID_READ_ERROR_STATUS, null);
    }

    public byte[] buildReadMountingSide() {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, SmoovProtocol.PID_MOUNTING_SIDE, null);
    }

    public byte[] buildWriteMountingSide(byte side) {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, SmoovProtocol.PID_MOUNTING_SIDE, new byte[]{side});
    }

    // ---- Buzzer Commands (SID=0x02) ----

    public byte[] buildWriteBuzzerState(byte state) {
        return buildPacket(SmoovProtocol.SERVICE_ID_BUZZER, SmoovProtocol.PID_BUZZER_STATE, new byte[]{state});
    }

    public byte[] buildReadBuzzerState() {
        return buildPacket(SmoovProtocol.SERVICE_ID_BUZZER, SmoovProtocol.PID_BUZZER_STATE, null);
    }

    // ---- LED Commands (SID=0x03) ----

    /**
     * Build WRITE_LED_STATE packet (Tail light).
     * @param state LED_STATE_OFF(0), LED_STATE_ON(1)
     */
    public byte[] buildWriteLedState(byte state) {
        return buildPacket(SmoovProtocol.SERVICE_ID_LED, SmoovProtocol.PID_LED_STATE, new byte[]{state});
    }

    public byte[] buildReadLedState() {
        return buildPacket(SmoovProtocol.SERVICE_ID_LED, SmoovProtocol.PID_LED_STATE, null);
    }

    // ---- Battery Management (SID=0x08) ----

    public byte[] buildReadSoc() {
        return buildPacket(SmoovProtocol.SERVICE_ID_BAT_MGMT, SmoovProtocol.PID_READ_SOC, null);
    }

    public byte[] buildReadBmsState() {
        return buildPacket(SmoovProtocol.SERVICE_ID_BAT_MGMT, SmoovProtocol.PID_BMS_STATE, null);
    }

    public byte[] buildReadShippingChargeLevel() {
        return buildPacket(SmoovProtocol.SERVICE_ID_BAT_MGMT, SmoovProtocol.PID_STATUS_SHIPPING_CHARGE, null);
    }

    public byte[] buildReadNominalCapacity() {
        return buildPacket(SmoovProtocol.SERVICE_ID_BAT_MGMT, SmoovProtocol.PID_STATUS_NOMINAL_CAPACITY, null);
    }

    // ---- Version (SID=0x09) ----

    public byte[] buildReadSwVersion() {
        return buildPacket(SmoovProtocol.SERVICE_ID_VERSION, SmoovProtocol.PID_SW_VERSION, null);
    }

    public byte[] buildReadSwVersionBootloader() {
        return buildPacket(SmoovProtocol.SERVICE_ID_VERSION, SmoovProtocol.PID_SW_VERSION_BOOTLOADER, null);
    }

    public byte[] buildReadHwVersion() {
        return buildPacket(SmoovProtocol.SERVICE_ID_VERSION, SmoovProtocol.PID_HW_VERSION, null);
    }

    // ---- Statistics (SID=0x0B) ----

    public byte[] buildReadStatisticalData() {
        return buildPacket(SmoovProtocol.SERVICE_ID_STATISTICS, SmoovProtocol.PID_STATISTICAL_DATA, null);
    }

    // ---- Current System Values (compound read) ----

    /**
     * Build read for current system values (SOC, speed, distance, error, etc.).
     * This maps to PID_AUTO_SPEED_STATE (0x60) which returns compound data.
     */
    public byte[] buildReadCurrentSystemValues() {
        return buildPacket(SmoovProtocol.SERVICE_ID_SYSTEM, SmoovProtocol.PID_AUTO_SPEED_STATE, null);
    }

    // ---- 32-Endpoint (Control Unit) Drive Commands ----
    // Header: SRC=0x04 (ECS/Remote), DST=0x00 (as observed in real remote captures)
    // These builders must be used with SmoovPacketBuilder.forControlUnit()

    /** Build the captured one-step speed impulse for endpoint 32 (SID=0x01, PID=0xE2). */
    public byte[] buildWriteRemoteSpeed32(byte speedIncrement) {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL,
                SmoovProtocol.PID_REMOTE_SPEED_STEP, new byte[]{speedIncrement});
    }

    /** Build the existing drive-mode command used to initialize the 32 session. */
    public byte[] buildWriteControlUnitMode32(byte mode) {
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL,
                SmoovProtocol.PID_SYSTEM_MODE, new byte[]{mode});
    }

    /**
     * F2-Stopp-Payload-Varianten (aus Original-Fernbedienungs-Captures).
     * <p>
     * Diese Werte sind Platzhalter – ersetze sie durch die echten 3 Bytes aus deinem Capture.
     * Variante A: wird bei kurzem und langem Drücken gesendet (erste 2 oder 3 Pakete)
     * Variante B: wird nur beim kurzen Drücken als 3. Paket gesendet
     * </p>
     */
    public static final byte[] F2_PAYLOAD_VARIANT_A = new byte[]{(byte) 0x01, 0x00, 0x00};
    public static final byte[] F2_PAYLOAD_VARIANT_B = new byte[]{(byte) 0x02, 0x00, 0x00};

    /**
     * Build F2 stop/standby command for endpoint 32 (SID=0x01, PID=0xF2, 3 Byte Payload).
     * Use with SmoovPacketBuilder.forControlUnit().
     *
     * @param variant F2_PAYLOAD_VARIANT_A or F2_PAYLOAD_VARIANT_B
     */
    public byte[] buildWriteRemoteStop32(byte[] variant) {
        if (variant == null || variant.length != 3) {
            throw new IllegalArgumentException("F2 payload must be exactly 3 bytes");
        }
        return buildPacket(SmoovProtocol.SERVICE_ID_DRIVE_CTRL,
                (byte) 0xF2, variant.clone());
    }
}