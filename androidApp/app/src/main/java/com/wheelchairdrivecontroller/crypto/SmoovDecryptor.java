package com.wheelchairdrivecontroller.crypto;

import com.wheelchairdrivecontroller.logging.SmoovLogger;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.util.Arrays;

/**
 * Decrypts SMOOV packets received from the BLE Notification Characteristic.
 *
 * <p>Decryption scheme:
 * <ol>
 *   <li>Remove byte-stuffing (0xEF 0xEF → 0xEF)</li>
 *   <li>Verify header marker (0xEF) and frame length</li>
 *   <li>Verify CRC-16</li>
 *   <li>Decrypt IV with AES-128-ECB → raw IV</li>
 *   <li>Decrypt payload with AES-128-CBC using raw IV</li>
 *   <li>Remove PKCS7 padding</li>
 * </ol>
 */
public final class SmoovDecryptor {

    private final SecretKeySpec keySpec;

    public SmoovDecryptor(byte[] aesKey) {
        if (aesKey == null || aesKey.length != 16) {
            SmoovLogger.log(SmoovLogger.Level.ERROR, "SmoovDecryptor", "Invalid AES key length: " + (aesKey != null ? aesKey.length : "null"));
            throw new IllegalArgumentException("AES key must be 16 bytes");
        }
        this.keySpec = new SecretKeySpec(aesKey, "AES");
        SmoovLogger.log(SmoovLogger.Level.DEBUG, "SmoovDecryptor", "Decryptor initialized");
    }

    /**
     * Decrypt a stuffed packet received from the BLE notification characteristic.
     *
     * @param stuffedPacket the byte-stuffed packet bytes
     * @return decrypted SPP payload, or {@code null} on failure (CRC, padding, format)
     */
    public byte[] decryptPacket(byte[] stuffedPacket) {
        if (stuffedPacket == null) {
            SmoovLogger.log(SmoovLogger.Level.ERROR, "SmoovDecryptor", "decryptPacket: null input");
            return null;
        }
        SmoovLogger.log(SmoovLogger.Level.DEBUG, "SmoovDecryptor", "Decrypting packet: " + stuffedPacket.length + " bytes stuffed data");
        DecryptedResult result = decryptVerbose(stuffedPacket);
        if (result == null) {
            SmoovLogger.log(SmoovLogger.Level.WARN, "SmoovDecryptor", "Decryption failed (CRC, padding, or format error)");
        }
        return result != null ? result.sppData : null;
    }

    /**
     * Decrypt with full details for debugging.
     */
    public DecryptedResult decryptVerbose(byte[] stuffedPacket) {
        // Remove byte stuffing
        byte[] destuffed = SmoovProtocol.removeDelimiters(stuffedPacket, SmoovProtocol.MAX_FRAME_LENGTH);
        if (destuffed == null || destuffed.length < SmoovProtocol.MIN_PACKET_LENGTH) {
            SmoovLogger.log(SmoovLogger.Level.WARN, "SmoovDecryptor", "Invalid frame after destuffing: " + (destuffed != null ? destuffed.length : "null"));
            return null;
        }
        if (destuffed[0] != SmoovProtocol.HEADER_MARKER) {
            return null;
        }

        int frameLength = ((destuffed[1] & 0xFF) << 8) | (destuffed[2] & 0xFF);
        if (frameLength < SmoovProtocol.MIN_PACKET_LENGTH - 1
                || frameLength > SmoovProtocol.MAX_FRAME_LENGTH
                || destuffed.length < frameLength + 1) {
            return null;
        }

        // Verify CRC
        int crcOffset = frameLength - 1;
        int crcReceived = ((destuffed[crcOffset] & 0xFF) << 8) | (destuffed[crcOffset + 1] & 0xFF);
        int crcCalculated = SmoovProtocol.calculateCrc(destuffed, frameLength - 1);
        if (crcCalculated != crcReceived) {
            return null;
        }

        // Extract encrypted IV (16 bytes after 3-byte header)
        int ivEncryptedStart = SmoovProtocol.HEADER_SIZE;
        byte[] ivEncrypted = Arrays.copyOfRange(destuffed, ivEncryptedStart, ivEncryptedStart + SmoovProtocol.IV_SIZE);

        // Decrypt IV with AES-ECB
        byte[] iv;
        try {
            Cipher ecb = Cipher.getInstance("AES/ECB/NoPadding");
            ecb.init(Cipher.DECRYPT_MODE, keySpec);
            iv = ecb.doFinal(ivEncrypted);
        } catch (Exception e) {
            return null;
        }

        // Decrypt payload with AES-CBC
        int dataStart = ivEncryptedStart + SmoovProtocol.IV_SIZE;
        // Python: encrypted_data_length = frame_length - data_start - 2 + 1
        // frame_length = 20 + encrypted_len, data_start = 19
        // => (20 + encrypted_len) - 19 - 2 + 1 = encrypted_len
        int encryptedDataLength = frameLength - dataStart - SmoovProtocol.CRC_SIZE + 1;
        if (encryptedDataLength <= 0) {
            return null;
        }
        byte[] encryptedData = Arrays.copyOfRange(destuffed, dataStart, dataStart + encryptedDataLength);

        byte[] decrypted;
        try {
            Cipher cbc = Cipher.getInstance("AES/CBC/NoPadding");
            cbc.init(Cipher.DECRYPT_MODE, keySpec, new IvParameterSpec(iv));
            decrypted = cbc.doFinal(encryptedData);
        } catch (Exception e) {
            return null;
        }

        // Remove PKCS7 padding
        if (decrypted.length == 0) {
            return null;
        }
        int padLen = decrypted[decrypted.length - 1] & 0xFF;
        if (padLen < 1 || padLen > 16 || padLen > decrypted.length) {
            return null;
        }
        // Verify padding bytes
        for (int i = decrypted.length - padLen; i < decrypted.length; i++) {
            if ((decrypted[i] & 0xFF) != padLen) {
                return null;
            }
        }
        byte[] sppData = Arrays.copyOf(decrypted, decrypted.length - padLen);

        return new DecryptedResult(sppData, destuffed, frameLength, ivEncrypted, iv, encryptedData, crcReceived, crcCalculated);
    }

    public static final class DecryptedResult {
        public final byte[] sppData;
        public final byte[] destuffedPacket;
        public final int frameLength;
        public final byte[] ivEncrypted;
        public final byte[] iv;
        public final byte[] encryptedData;
        public final int crcReceived;
        public final int crcCalculated;

        public DecryptedResult(byte[] sppData, byte[] destuffedPacket, int frameLength,
                               byte[] ivEncrypted, byte[] iv, byte[] encryptedData,
                               int crcReceived, int crcCalculated) {
            this.sppData = sppData;
            this.destuffedPacket = destuffedPacket;
            this.frameLength = frameLength;
            this.ivEncrypted = ivEncrypted;
            this.iv = iv;
            this.encryptedData = encryptedData;
            this.crcReceived = crcReceived;
            this.crcCalculated = crcCalculated;
        }
    }
}