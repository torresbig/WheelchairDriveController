package com.wheelchairdrivecontroller.crypto;

import com.wheelchairdrivecontroller.logging.SmoovLogger;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Encrypts SMOOV SPP packets for transmission over BLE.
 *
 * <p>Encryption scheme (identical to e-motion M25):
 * <ol>
 *   <li>Generate random 16-byte IV</li>
 *   <li>Encrypt IV with AES-128-ECB → Encrypted IV (16 bytes)</li>
 *   <li>PKCS7-pad the SPP payload</li>
 *   <li>Encrypt padded payload with AES-128-CBC using the raw IV</li>
 *   <li>Calculate CRC-16 over the raw frame (header + encrypted IV + encrypted data)</li>
 *   <li>Assemble: Header(0xEF, len_hi, len_lo) + Encrypted IV + Encrypted Data + CRC</li>
 *   <li>Apply byte-stuffing (0xEF → 0xEF 0xEF)</li>
 * </ol>
 */
public final class SmoovEncryptor {

    private final SecretKeySpec keySpec;
    private final SecureRandom random = new SecureRandom();

    public SmoovEncryptor(byte[] aesKey) {
        if (aesKey == null || aesKey.length != 16) {
            SmoovLogger.log(SmoovLogger.Level.ERROR, "SmoovEncryptor", "Invalid AES key length: " + (aesKey != null ? aesKey.length : "null"));
            throw new IllegalArgumentException("AES key must be 16 bytes");
        }
        this.keySpec = new SecretKeySpec(aesKey, "AES");
        SmoovLogger.log(SmoovLogger.Level.DEBUG, "SmoovEncryptor", "Encryptor initialized");
    }

    /**
     * Encrypt an SPP payload into a complete wire-ready packet.
     *
     * @param sppData the decrypted SPP payload (6+ bytes: proto, telegram, src, dest, service, param, payload...)
     * @return byte-stuffed packet ready to send over BLE Write Characteristic
     */
    public byte[] encryptPacket(byte[] sppData) {
        if (sppData == null) {
            SmoovLogger.log(SmoovLogger.Level.ERROR, "SmoovEncryptor", "encryptPacket: null input");
            return null;
        }
        SmoovLogger.log(SmoovLogger.Level.DEBUG, "SmoovEncryptor", "Encrypting packet: " + sppData.length + " bytes SPP data");
        // PKCS7 padding
        int blockSize = 16;
        int padLen = blockSize - (sppData.length % blockSize);
        byte[] padded = Arrays.copyOf(sppData, sppData.length + padLen);
        Arrays.fill(padded, sppData.length, padded.length, (byte) padLen);

        // Random IV
        byte[] iv = new byte[16];
        random.nextBytes(iv);

        try {
            // Encrypt IV with AES-ECB
            Cipher ecb = Cipher.getInstance("AES/ECB/NoPadding");
            ecb.init(Cipher.ENCRYPT_MODE, keySpec);
            byte[] ivEncrypted = ecb.doFinal(iv);

            // Encrypt payload with AES-CBC
            Cipher cbc = Cipher.getInstance("AES/CBC/NoPadding");
            cbc.init(Cipher.ENCRYPT_MODE, keySpec, new IvParameterSpec(iv));
            byte[] encryptedData = cbc.doFinal(padded);

            // Build frame: Header + Encrypted IV + Encrypted Data
            // Length field = bytes after header = IV(16) + encryptedData + CRC(2)
            int frameLength = 16 + encryptedData.length + 2; // -1? No, see Python: frame_length = HEADER_SIZE + len(payload) + 2 - 1
            // Python: frame_length = HEADER_SIZE + len(payload) + 2 - 1 where payload = iv_encrypted + encrypted_data
            // So frame_length = 3 + 16 + encryptedData.length + 2 - 1 = 20 + encryptedData.length
            // Wait, the frame includes the 3-byte header.
            // Let's re-read: frame = bytearray([HEADER_MARKER, (frame_length >> 8) & 0xFF, frame_length & 0xFF])
            // frame.extend(payload)  -> payload is iv_encrypted + encrypted_data
            // crc = calculate_crc(bytes(frame), len(frame))
            // frame.append(crc_hi); frame.append(crc_lo)
            // So the CRC covers the header + payload (iv_encrypted + encrypted_data)
            // frame_length is the length of the frame INCLUDING header but EXCLUDING the CRC bytes.
            // frame_length = 3 + 16 + encryptedData.length = 19 + encryptedData.length

            int payloadLength = 16 + encryptedData.length; // iv_encrypted + encrypted_data
            // Python: frame_length = HEADER_SIZE + len(payload) + 2 - 1 = 3 + (16+encrypted_len) + 2 - 1 = 20 + encrypted_len
            int frameLengthCorrect = SmoovProtocol.HEADER_SIZE + payloadLength + 1;

            ByteBuffer frame = ByteBuffer.allocate(frameLengthCorrect + 1);
            frame.put(SmoovProtocol.HEADER_MARKER);
            frame.put((byte) ((frameLengthCorrect >> 8) & 0xFF));
            frame.put((byte) (frameLengthCorrect & 0xFF));
            frame.put(ivEncrypted);
            frame.put(encryptedData);

            // Calculate CRC over the frame (without CRC bytes themselves)
            // Python: crc = calculate_crc(bytes(frame), len(frame)) where len(frame) == frame_length
            // frame_length in header = actual_frame_length + 1
            // So CRC is calculated over frame_length - 1 bytes
            byte[] frameForCrc = new byte[frameLengthCorrect - 1];
            System.arraycopy(frame.array(), 0, frameForCrc, 0, frameLengthCorrect - 1);
            int crc = SmoovProtocol.calculateCrc(frameForCrc, frameLengthCorrect - 1);

            frame.put((byte) ((crc >> 8) & 0xFF));
            frame.put((byte) (crc & 0xFF));

            // Extract the frame with CRC
            byte[] rawPacket = new byte[frameLengthCorrect + 1];
            System.arraycopy(frame.array(), 0, rawPacket, 0, rawPacket.length);

            // Byte stuffing
            return SmoovProtocol.addDelimiters(rawPacket);

        } catch (Exception e) {
            throw new RuntimeException("Encryption failed", e);
        }
    }

    /**
     * Encrypt with verbose output for debugging.
     */
    public EncryptedResult encryptVerbose(byte[] sppData) {
        int blockSize = 16;
        int padLen = blockSize - (sppData.length % blockSize);
        byte[] padded = Arrays.copyOf(sppData, sppData.length + padLen);
        Arrays.fill(padded, sppData.length, padded.length, (byte) padLen);

        byte[] iv = new byte[16];
        random.nextBytes(iv);

        try {
            Cipher ecb = Cipher.getInstance("AES/ECB/NoPadding");
            ecb.init(Cipher.ENCRYPT_MODE, keySpec);
            byte[] ivEncrypted = ecb.doFinal(iv);

            Cipher cbc = Cipher.getInstance("AES/CBC/NoPadding");
            cbc.init(Cipher.ENCRYPT_MODE, keySpec, new IvParameterSpec(iv));
            byte[] encryptedData = cbc.doFinal(padded);

            int payloadLength = 16 + encryptedData.length;
            // Python: frame_length = HEADER_SIZE + len(payload) + 2 - 1 = 3 + (16+encrypted_len) + 2 - 1 = 20 + encrypted_len
            int frameLength = SmoovProtocol.HEADER_SIZE + payloadLength + 1;

            ByteBuffer frame = ByteBuffer.allocate(frameLength + 1);
            frame.put(SmoovProtocol.HEADER_MARKER);
            frame.put((byte) ((frameLength >> 8) & 0xFF));
            frame.put((byte) (frameLength & 0xFF));
            frame.put(ivEncrypted);
            frame.put(encryptedData);

            byte[] frameForCrc = new byte[frameLength - 1];
            System.arraycopy(frame.array(), 0, frameForCrc, 0, frameLength - 1);
            int crc = SmoovProtocol.calculateCrc(frameForCrc, frameLength - 1);

            frame.put((byte) ((crc >> 8) & 0xFF));
            frame.put((byte) (crc & 0xFF));

            byte[] rawPacket = new byte[frameLength + 1];
            System.arraycopy(frame.array(), 0, rawPacket, 0, rawPacket.length);

            byte[] stuffedPacket = SmoovProtocol.addDelimiters(rawPacket);

            return new EncryptedResult(stuffedPacket, rawPacket, iv, ivEncrypted, encryptedData, frameLength, crc);

        } catch (Exception e) {
            throw new RuntimeException("Encryption failed", e);
        }
    }

    public static final class EncryptedResult {
        public final byte[] stuffedPacket;       // wire-ready
        public final byte[] rawPacket;           // without stuffing, with CRC
        public final byte[] iv;
        public final byte[] ivEncrypted;
        public final byte[] encryptedData;
        public final int frameLength;
        public final int crc;

        public EncryptedResult(byte[] stuffedPacket, byte[] rawPacket, byte[] iv,
                               byte[] ivEncrypted, byte[] encryptedData, int frameLength, int crc) {
            this.stuffedPacket = stuffedPacket;
            this.rawPacket = rawPacket;
            this.iv = iv;
            this.ivEncrypted = ivEncrypted;
            this.encryptedData = encryptedData;
            this.frameLength = frameLength;
            this.crc = crc;
        }
    }
}