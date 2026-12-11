package com.wheelchairdrivecontroller.crypto;

import com.wheelchairdrivecontroller.logging.SmoovLogger;

/**
 * Converts an Alber SMOOV / e-motion QR code string into a 16-byte AES-128 key.
 *
 * <p>The QR code contains a 22-character "UPK" string drawn from a proprietary
 * 64-character alphabet. Each character encodes 6 bits, giving 132 bits total.
 * The first 4 bits are discarded, leaving exactly 128 bits = one AES key.</p>
 *
 * <p>Reference: m5squared / m25_qr_to_key.py</p>
 */
public final class SmoovKeyDerivation {

    /** The proprietary 64-character alphabet used by Alber's UPK encoding. */
    private static final char[] UPK_CHARSET = {
        'A', 'B', 'C', 'D', 'E', 'F', 'G', 'H', 'J', 'K', 'L', 'M', 'N', 'P', 'Q', 'R',
        'S', 'T', 'U', 'V', 'W', 'X', 'Y', 'Z',
        'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h', 'i', 'j', 'k', 'm', 'n', 'o', 'p', 'q',
        'r', 's', 't', 'u', 'v', 'w', 'x', 'y', 'z',
        '1', '2', '3', '4', '5', '6', '7', '8', '9', '+', '#', '@', '&', '?', '/'
    };

    private static final int QR_LENGTH = 22;
    private static final int KEY_LENGTH = 16; // bytes

    private SmoovKeyDerivation() {
        // utility class
    }

    /**
     * Convert a 22-character QR code string into a 16-byte AES key.
     *
     * @param qrCode the 22-character QR string (case-sensitive)
     * @return 16-byte AES key, or {@code null} on invalid input
     */
    public static byte[] qrToKey(String qrCode) {
        if (qrCode == null) {
            SmoovLogger.log(SmoovLogger.Level.WARN, "SmoovKeyDerivation", "qrToKey: null input");
            return null;
        }
        if (qrCode.length() != QR_LENGTH) {
            SmoovLogger.log(SmoovLogger.Level.WARN, "SmoovKeyDerivation", "qrToKey: invalid length " + qrCode.length() + " (expected 22)");
            return null;
        }

        // Build the 132-bit binary string from the 6-bit indices.
        StringBuilder binary = new StringBuilder(132);
        for (int i = 0; i < qrCode.length(); i++) {
            char c = qrCode.charAt(i);
            int index = indexOfCharset(c);
            if (index < 0) {
                return null;
            }
            binary.append(String.format("%06d", Integer.parseInt(Integer.toBinaryString(index))));
        }

        // Drop the first 4 bits -> 128 bits = 16 bytes.
        String keyBits = binary.substring(4, 132);
        if (keyBits.length() != 128) {
            return null;
        }

        byte[] key = new byte[KEY_LENGTH];
        for (int i = 0; i < KEY_LENGTH; i++) {
            int byteVal = Integer.parseInt(keyBits.substring(i * 8, i * 8 + 8), 2);
            key[i] = (byte) byteVal;
        }
        return key;
    }

    /**
     * Convert a 16-byte AES key to its 32-character hex string representation.
     */
    public static String keyToHex(byte[] key) {
        if (key == null || key.length != KEY_LENGTH) {
            return null;
        }
        StringBuilder sb = new StringBuilder(32);
        for (byte b : key) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static int indexOfCharset(char c) {
        for (int i = 0; i < UPK_CHARSET.length; i++) {
            if (UPK_CHARSET[i] == c) {
                return i;
            }
        }
        return -1;
    }
}