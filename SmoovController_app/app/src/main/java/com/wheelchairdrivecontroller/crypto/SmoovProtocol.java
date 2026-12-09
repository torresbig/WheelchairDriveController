package com.wheelchairdrivecontroller.crypto;

import java.util.Arrays;

/**
 * Protocol constants and utilities for the Alber SMOOV One packet format.
 * Based on APK analysis (CommunicationProtocol.java).
 *
 * <p>Packet structure on the wire (after byte-stuffing):</p>
 * <pre>
 *   +--------+--------+--------+------------------+------------------+--------+--------+
 *   |  0xEF  | LEN_HI | LEN_LO |  Encrypted IV    | Encrypted Data   | CRC_HI | CRC_LO |
 *   |  (1)   |  (1)   |  (1)   |      (16)        |    (variable)    |  (1)   |  (1)   |
 *   +--------+--------+--------+------------------+------------------+--------+--------+
 * </pre>
 *
 * <p>Decrypted SPP payload (inside the AES-CBC decrypted data):</p>
 * <pre>
 *   +----------+----------+--------+--------+----------+----------+------------+
 *   | Proto ID | Telegram | Source | Dest   | Service  | Param    | Payload    |
 *   |   (1)    |   ID (1) | ID (1) | ID (1) |  ID (1)  |  ID (1)  | (variable) |
 *   +----------+----------+--------+--------+----------+----------+------------+
 * </pre>
 */
public final class SmoovProtocol {

    // ---- Wire format ----
    public static final byte HEADER_MARKER = (byte) 0xEF;
    public static final int HEADER_SIZE = 3;          // 0xEF + 2 byte length (MSB first)
    public static final int IV_SIZE = 16;
    public static final int CRC_SIZE = 2;
    public static final int MIN_PACKET_LENGTH = HEADER_SIZE + IV_SIZE + 16 + CRC_SIZE;
    public static final int MAX_FRAME_LENGTH = 293;   // incl. header+CRC, before stuffing

    // ---- SPP Payload header positions ----
    // When AES is ACTIVE, the SPP header is 6 bytes WITH protocol ID:
    //   [ProtoID=1][TelegramID][Source][Dest][Service][Param][Payload...]
    public static final int POS_PROTOCOL_ID = 0;
    public static final int POS_TELEGRAM_ID = 1;
    public static final int POS_SOURCE_ID = 2;
    public static final int POS_DEST_ID = 3;
    public static final int POS_SERVICE_ID = 4;
    public static final int POS_PARAM_ID = 5;
    public static final int POS_PAYLOAD = 6;
    public static final int SPP_HEADER_SIZE_WITH_PROT = 6;
    public static final int MIN_SPP_PACKET_SIZE = 6;

    // When AES is NOT active (pairing mode), the SPP header is 5 bytes WITHOUT protocol ID:
    //   [TelegramID][Source][Dest][Service][Param][Payload...]
    // (matches DatagramPacket constructor with useProtID=false)
    public static final int POS_TELEGRAM_ID_NO_PROT = 0;
    public static final int POS_SOURCE_ID_NO_PROT = 1;
    public static final int POS_DEST_ID_NO_PROT = 2;
    public static final int POS_SERVICE_ID_NO_PROT = 3;
    public static final int POS_PARAM_ID_NO_PROT = 4;
    public static final int POS_PAYLOAD_NO_PROT = 5;
    public static final int SPP_HEADER_SIZE_NO_PROT = 5;
    public static final int MIN_SPP_PACKET_SIZE_NO_PROT = 5;
    public static final int MIN_LIGHT_PACKET_LENGTH = HEADER_SIZE + SPP_HEADER_SIZE_NO_PROT + CRC_SIZE;

    // ---- Device IDs (Source/Dest) ----
    public static final byte DEST_ID_SMOOV = 0x01;
    public static final byte SRC_ID_SMOOV = 0x01;
    public static final byte SRC_ID_SMARTPHONE = 0x05;
    public static final byte DEST_ID_ECS = 0x04;
    public static final byte SRC_ID_ECS = 0x04; // Source ID for Control Unit / ECS (Remote)
    // Destination byte of every packet and ACK the real remote (SRC=0x04) sent in all captures.
    public static final byte DEST_ID_REMOTE_TRAFFIC = 0x00;
    public static final byte SRC_ID_UNISERVICE = 0x06;
    public static final byte SRC_ID_PROD_TEST = 0x07;
    public static final byte SRC_ID_DEBUG_APP = 0x0F;

    // ---- Service IDs (SID) ----
    public static final byte SERVICE_ID_SYSTEM = 0x00;
    public static final byte SERVICE_ID_DRIVE_CTRL = 0x01;
    public static final byte SERVICE_ID_BUZZER = 0x02;
    public static final byte SERVICE_ID_LED = 0x03;
    public static final byte SERVICE_ID_BAT_MGMT = 0x08;
    public static final byte SERVICE_ID_VERSION = 0x09;
    public static final byte SERVICE_ID_STATISTICS = 0x0B;
    public static final byte SERVICE_ID_MEMORY = 0x10;
    public static final byte SERVICE_ID_PAIRING = 0x18;
    public static final byte SERVICE_ID_ERROR = 0x7F;

    // Alias for ARBITRATION service (original protocol uses SID=0 for arbitration)
    // Note: Same value as SYSTEM; differentiated by PID + payload presence
    public static final byte SERVICE_ID_ARBITRATION = 0x00;

    // Generic transport ACK/NACK response parameter.
    public static final byte PID_ACKNOWLEDGE = (byte) 0xFF;

    // ---- Parameter IDs (PID) per Service ----

    // SYSTEM (SID=0x00)
    public static final byte PID_SYSTEM_MODE = 0x10;           // Read/Write
    public static final byte PID_FACTORY_RESET = 0x20;         // Write
    public static final byte PID_SOFTWARE_RESET = 0x30;        // Write
    public static final byte PID_PAIRING_START = 0x40;         // Write
    public static final byte PID_DISCONNECT = 0x50;            // Write
    public static final byte PID_AUTO_SPEED_STATE = 0x60;      // Read/Write
    public static final byte PID_STANDBY_SWITCHOFF_TIME = 0x70; // Read/Write

    // ARBITRATION (SID=0x00) — Original protocol uses ARBITRATION service for disconnect announcement
    // Note: Same PID value as SYSTEM_MODE; differentiated by NO payload vs 1-byte mode payload
    public static final byte PID_INTENDED_DISCONNECT = 0x10;   // Write, no payload

    // DRIVE_CTRL (SID=0x01)
    public static final byte PID_DRIVE_PROFILE = 0x12;         // Read/Write
    public static final byte PID_DRIVE_MODE_PARAMS = 0x22;     // Read/Write
    public static final byte PID_MOUNTING_SIDE = 0x32;         // Read/Write
    public static final byte PID_REMOTE_SPEED = 0x42;          // Write
    public static final byte PID_REMOTE_SPEED_STEP = (byte) 0xE2; // Observed one-step remote impulse on endpoint 32
    public static final byte PID_READ_CURRENT_SYSTEM_VALUES = (byte) 0xD1;
    public static final byte PID_CURRENT_SYSTEM_VALUES = (byte) 0xD2;
    public static final byte PID_ASSIST_LEVEL = 0x52;          // Write
    public static final byte PID_SPEED_PRESELECTION_CU = 0x62; // Write
    public static final byte PID_DRIVE_ERROR_CODE = 0x72;      // Read

    // BUZZER (SID=0x02)
    public static final byte PID_BUZZER_STATE = 0x12;          // Read/Write

    // LED (SID=0x03)
    public static final byte PID_LED_STATE = 0x12;             // Read/Write

    // BAT_MGMT (SID=0x08)
    public static final byte PID_READ_SOC = 0x11;              // Read request
    public static final byte PID_SOC = 0x12;                   // SOC status response
    public static final byte PID_STATUS_SHIPPING_CHARGE = 0x22; // Read
    public static final byte PID_STATUS_NOMINAL_CAPACITY = 0x62; // Read
    public static final byte PID_BMS_STATE = 0x72;             // Read

    // VERSION (SID=0x09)
    public static final byte PID_SW_VERSION = 0x22;            // Read
    public static final byte PID_SW_VERSION_BOOTLOADER = 0x32; // Read
    public static final byte PID_HW_VERSION = 0x42;            // Read

    // STATISTICS (SID=0x0B)
    public static final byte PID_STATISTICAL_DATA = 0x22;      // Read

    // MEMORY (SID=0x10)
    public static final byte PID_READ_PREPARATION = 0x10;      // Write
    public static final byte PID_READ_MEMORY = 0x20;           // Write
    public static final byte PID_WRITE_PREPARATION = 0x24;     // Write
    public static final byte PID_WRITE_MEMORY = 0x30;          // Write
    public static final byte PID_ERASE_MEMORY = 0x32;          // Write

    // PAIRING (SID=0x18)
    public static final byte PID_PAIRING_PROCESS = 0x10;       // Write (encryption key)
    public static final byte PID_CONTROL_ENDPOINT_PROBE_RESPONSE = 0x12; // Experimental 32 response
    public static final byte PID_PAIRING_STATE = 0x22;         // Read (legacy)

    // PAIRING via DRIVE_CTRL (SID=0x01) — from APK decompilation of DatagramPacketBuilder
    public static final byte PID_START_PAIRING_PROCESS = (byte) 0xC0;   // Write, no payload
    public static final byte PID_READ_PAIRING_PROCESS_STATE = (byte) 0xC1;  // Read, no payload
    public static final byte PID_PAIRING_PROCESS_STATUS = (byte) 0xC2;   // Pairing process status response

    // ERROR (SID=0x7F)
    public static final byte PID_ERROR_CODE = 0x12;            // Read
    public static final byte PID_READ_ERROR_STATUS = 0x11;     // Read request, reply is PID_ERROR_CODE

    // ---- System Modes ----
    public static final byte SYSTEM_MODE_OFF = 0x00;
    public static final byte SYSTEM_MODE_STANDBY = 0x01;
    public static final byte SYSTEM_MODE_ACTIVE = 0x02;
    public static final byte SYSTEM_MODE_ERROR = 0x03;

    // Observed status values in the 32 endpoint's drive-mode poll, distinct from F6 system modes.
    public static final byte CONTROL_UNIT_MODE_ON = 0x01;
    public static final byte CONTROL_UNIT_MODE_STANDBY = 0x02;

    // ---- Drive Profiles ----
    public static final byte DRIVE_PROFILE_ECO = 0x00;
    public static final byte DRIVE_PROFILE_TOUR = 0x01;
    public static final byte DRIVE_PROFILE_SPORT = 0x02;
    public static final byte DRIVE_PROFILE_MY = 0x03;

    // ---- Auto Speed State ----
    public static final byte AUTO_SPEED_OFF = 0x00;
    public static final byte AUTO_SPEED_ON = 0x01;

    // ---- LED State ----
    public static final byte LED_STATE_OFF = 0x00;
    public static final byte LED_STATE_ON = 0x01;

    // ---- Mounting Side ----
    public static final byte MOUNTING_SIDE_LEFT = 0x00;
    public static final byte MOUNTING_SIDE_RIGHT = 0x01;

    // ---- BMS State ----
    public static final byte BMS_STATE_CHARGING = 0x00;
    public static final byte BMS_STATE_DISCHARGING = 0x01;
    public static final byte BMS_STATE_FULL = 0x02;
    public static final byte BMS_STATE_ERROR = 0x03;

    // ---- Connection State ----
    public static final byte CONNECTION_STATE_NOT_CONNECTED = 0x00;
    public static final byte CONNECTION_STATE_CONNECTED = 0x01;

    // ---- Assist Levels ----
    public static final byte ASSIST_LEVEL_OFF = 0x00;
    public static final byte ASSIST_LEVEL_ECO = 0x01;
    public static final byte ASSIST_LEVEL_TOUR = 0x02;
    public static final byte ASSIST_LEVEL_SPORT = 0x03;

    // ---- Buzzer State ----
    public static final byte BUZZER_STATE_OFF = 0x00;
    public static final byte BUZZER_STATE_ON = 0x01;

    // ---- Pairing Process ----
    public static final byte PAIRING_NOT_IN_PROGRESS = 0x00;
    public static final byte PAIRING_IN_PROGRESS = 0x01;
    public static final byte PAIRING_CONFIRMED = 0x02;
    public static final byte PAIRING_TIMEOUT = 0x03;

    // ---- Key Owner ----
    public static final byte KEY_OWNER_CONTROL_UNIT = 0x00;

    // ---- Reset State ----
    public static final byte RESET_STATE_NO_RESET = 0x00;
    public static final byte RESET_STATE_FACTORY_RESET = 0x01;
    public static final byte RESET_STATE_SOFTWARE_RESET = 0x02;

    // ---- Acknowledge Codes ----
    public static final byte ACK = 0x00;
    public static final byte NACK_GENERAL = (byte) 0x80;     // -128
    public static final byte NACK_SID = (byte) 0x81;         // -127
    public static final byte NACK_PID = (byte) 0x82;         // -126
    public static final byte NACK_LENGTH = (byte) 0x83;      // -125
    public static final byte NACK_CHKSUM = (byte) 0x84;      // -124
    public static final byte NACK_COND = (byte) 0x85;        // -123
    public static final byte NACK_SEC_ACC = (byte) 0x86;     // -122
    public static final byte NACK_CMD_NOT_EXEC = (byte) 0x87; // -121

    // ---- Telegram ID ----
    public static final byte DEFAULT_TELEGRAM_ID = (byte) 0x80; // -128 signed, wraps at 255 (0x80..0xFF)

    // ---- Protocol ID ----
    public static final byte PROTOCOL_ID_STANDARD = 0x01;

    private SmoovProtocol() {}

    // CRC-16 Lookup Table (polynomial 0x8005, init 0xFFFF)
    private static final int[] CRC_TABLE = {
        0x0000, 0xC0C1, 0xC181, 0x0140, 0xC301, 0x03C0, 0x0280, 0xC241,
        0xC601, 0x06C0, 0x0780, 0xC741, 0x0500, 0xC5C1, 0xC481, 0x0440,
        0xCC01, 0x0CC0, 0x0D80, 0xCD41, 0x0F00, 0xCFC1, 0xCE81, 0x0E40,
        0x0A00, 0xCAC1, 0xCB81, 0x0B40, 0xC901, 0x09C0, 0x0880, 0xC841,
        0xD801, 0x18C0, 0x1980, 0xD941, 0x1B00, 0xDBC1, 0xDA81, 0x1A40,
        0x1E00, 0xDEC1, 0xDF81, 0x1F40, 0xDD01, 0x1DC0, 0x1C80, 0xDC41,
        0x1400, 0xD4C1, 0xD581, 0x1540, 0xD701, 0x17C0, 0x1680, 0xD641,
        0xD201, 0x12C0, 0x1380, 0xD341, 0x1100, 0xD1C1, 0xD081, 0x1040,
        0xF001, 0x30C0, 0x3180, 0xF141, 0x3300, 0xF3C1, 0xF281, 0x3240,
        0x3600, 0xF6C1, 0xF781, 0x3740, 0xF501, 0x35C0, 0x3480, 0xF441,
        0x3C00, 0xFCC1, 0xFD81, 0x3D40, 0xFF01, 0x3FC0, 0x3E80, 0xFE41,
        0xFA01, 0x3AC0, 0x3B80, 0xFB41, 0x3900, 0xF9C1, 0xF881, 0x3840,
        0x2800, 0xE8C1, 0xE981, 0x2940, 0xEB01, 0x2BC0, 0x2A80, 0xEA41,
        0xEE01, 0x2EC0, 0x2F80, 0xEF41, 0x2D00, 0xEDC1, 0xEC81, 0x2C40,
        0xE401, 0x24C0, 0x2580, 0xE541, 0x2700, 0xE7C1, 0xE681, 0x2640,
        0x2200, 0xE2C1, 0xE381, 0x2340, 0xE101, 0x21C0, 0x2080, 0xE041,
        0xA001, 0x60C0, 0x6180, 0xA141, 0x6300, 0xA3C1, 0xA281, 0x6240,
        0x6600, 0xA6C1, 0xA781, 0x6740, 0xA501, 0x65C0, 0x6480, 0xA441,
        0x6C00, 0xACC1, 0xAD81, 0x6D40, 0xAF01, 0x6FC0, 0x6E80, 0xAE41,
        0xAA01, 0x6AC0, 0x6B80, 0xAB41, 0x6900, 0xA9C1, 0xA881, 0x6840,
        0x7800, 0xB8C1, 0xB981, 0x7940, 0xBB01, 0x7BC0, 0x7A80, 0xBA41,
        0xBE01, 0x7EC0, 0x7F80, 0xBF41, 0x7D00, 0xBDC1, 0xBC81, 0x7C40,
        0xB401, 0x74C0, 0x7580, 0xB541, 0x7700, 0xB7C1, 0xB681, 0x7640,
        0x7200, 0xB2C1, 0xB381, 0x7340, 0xB101, 0x71C0, 0x7080, 0xB041,
        0x5000, 0x90C1, 0x9181, 0x5140, 0x9301, 0x53C0, 0x5280, 0x9241,
        0x9601, 0x56C0, 0x5780, 0x9741, 0x5500, 0x95C1, 0x9481, 0x5440,
        0x9C01, 0x5CC0, 0x5D80, 0x9D41, 0x5F00, 0x9FC1, 0x9E81, 0x5E40,
        0x5A00, 0x9AC1, 0x9B81, 0x5B40, 0x9901, 0x59C0, 0x5880, 0x9841,
        0x8801, 0x48C0, 0x4980, 0x8941, 0x4B00, 0x8BC1, 0x8A81, 0x4A40,
        0x4E00, 0x8EC1, 0x8F81, 0x4F40, 0x8D01, 0x4DC0, 0x4C80, 0x8C41,
        0x4400, 0x84C1, 0x8581, 0x4540, 0x8701, 0x47C0, 0x4680, 0x8641,
        0x8201, 0x42C0, 0x4380, 0x8341, 0x4100, 0x81C1, 0x8081, 0x4040
    };

    /**
     * Calculate CRC-16 (polynomial 0x8005, init 0xFFFF) over the given data.
     *
     * @param data  byte array
     * @param length number of bytes to process (typically data.length)
     * @return 16-bit CRC value
     */
    public static int calculateCrc(byte[] data, int length) {
        int crc = 0xFFFF;
        for (int i = 0; i < length; i++) {
            int idx = (crc ^ data[i]) & 0xFF;
            crc = (crc >>> 8) ^ CRC_TABLE[idx];
        }
        return crc & 0xFFFF;
    }

    /**
     * Apply byte-stuffing: every 0xEF in the payload (after the first byte)
     * becomes 0xEF 0xEF. The first byte (the header marker) is never stuffed.
     */
    public static byte[] addDelimiters(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return raw;
        }
        byte[] maxStuffed = new byte[raw.length * 2];
        int pos = 0;
        maxStuffed[pos++] = raw[0]; // first byte (0xEF header) never stuffed
        for (int i = 1; i < raw.length; i++) {
            maxStuffed[pos++] = raw[i];
            if (raw[i] == HEADER_MARKER) {
                maxStuffed[pos++] = HEADER_MARKER;
            }
        }
        byte[] result = new byte[pos];
        System.arraycopy(maxStuffed, 0, result, 0, pos);
        return result;
    }

    /**
     * Remove byte-stuffing. Returns null on failure (malformed).
     */
    public static byte[] removeDelimiters(byte[] stuffed, int maxLength) {
        if (stuffed == null || stuffed.length > maxLength * 2) {
            return null;
        }
        byte[] output = new byte[stuffed.length];
        int pos = 0;
        boolean flag = true; // true = next 0xEF is a real header marker

        for (byte b : stuffed) {
            if (b == HEADER_MARKER) {
                if (flag) {
                    output[pos++] = b;
                    flag = false;
                } else {
                    flag = true; // escaped 0xEF, skip this one
                }
            } else {
                output[pos++] = b;
                flag = false;
            }
        }
        byte[] result = new byte[pos];
        System.arraycopy(output, 0, result, 0, pos);
        return result;
    }

    /**
     * Apply "light encryption" (byte-addition cipher) to a frame.
     * Matches DatagramPacket.encrypt(byte): adds the key to every byte from index 3 to end.
     * Used for all pre-AES communication (pairing handshake).
     */
    public static byte[] lightEncrypt(byte[] frame, byte key) {
        byte[] result = frame.clone();
        for (int i = 3; i < result.length; i++) {
            result[i] = (byte) (result[i] + key);
        }
        return result;
    }

    public static byte[] encodeLightPacket(byte[] sppData, byte key) {
        if (sppData == null || sppData.length < SPP_HEADER_SIZE_NO_PROT) {
            throw new IllegalArgumentException("Pairing SPP packet is too short");
        }

        int dataLength = HEADER_SIZE + sppData.length;
        int frameLength = dataLength + 1;
        byte[] raw = new byte[dataLength];
        raw[0] = HEADER_MARKER;
        raw[1] = (byte) (frameLength >>> 8);
        raw[2] = (byte) frameLength;
        System.arraycopy(sppData, 0, raw, HEADER_SIZE, sppData.length);

        byte[] encrypted = lightEncrypt(raw, key);
        int crc = calculateCrc(encrypted, dataLength);
        byte[] frame = Arrays.copyOf(encrypted, dataLength + CRC_SIZE);
        frame[dataLength] = (byte) (crc >>> 8);
        frame[dataLength + 1] = (byte) crc;
        return addDelimiters(frame);
    }

    /**
     * Reverse "light encryption" (byte-subtraction cipher).
     * Matches DatagramPacket.decrypt(byte): subtracts the key from every byte from
     * index 3 to length-2 (excluding the 2 CRC bytes).
     */
    public static byte[] lightDecrypt(byte[] frame, byte key) {
        byte[] result = frame.clone();
        for (int i = 3; i < result.length - 2; i++) {
            result[i] = (byte) (result[i] - key);
        }
        return result;
    }

    /**
     * Verify a complete stuffed packet and extract the destuffed frame.
     * Returns null if CRC fails or frame is malformed.
     */
    public static byte[] verifyAndDestuff(byte[] stuffed) {
        byte[] destuffed = removeDelimiters(stuffed, MAX_FRAME_LENGTH);
        if (destuffed == null || destuffed.length < MIN_LIGHT_PACKET_LENGTH) {
            return null;
        }
        if (destuffed[0] != HEADER_MARKER) {
            return null;
        }
        int frameLength = ((destuffed[1] & 0xFF) << 8) | (destuffed[2] & 0xFF);
        if (frameLength < MIN_LIGHT_PACKET_LENGTH - 1
                || frameLength > MAX_FRAME_LENGTH
                || destuffed.length < frameLength + 1) {
            return null;
        }
        // CRC is at frameLength-1 and frameLength (0-indexed within destuffed)
        int crcOffset = frameLength - 1;
        int crcReceived = ((destuffed[crcOffset] & 0xFF) << 8) | (destuffed[crcOffset + 1] & 0xFF);
        int crcCalculated = calculateCrc(destuffed, frameLength - 1);
        if (crcCalculated != crcReceived) {
            return null;
        }
        // Return the complete frame (header + payload + CRC)
        byte[] frame = new byte[frameLength + 1];
        System.arraycopy(destuffed, 0, frame, 0, frameLength + 1);
        return frame;
    }
}