package com.torres.smoovcontroller.ble;

import android.util.Log;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKeys;

/**
 * Persistent, encrypted storage for SMOOV AES-128 encryption keys.
 *
 * <p>Uses {@link EncryptedSharedPreferences} backed by an AES-256-GCM master key
 * in the Android Keystore. Keys are stored per MAC address so a device that has
 * already been paired does not need to repeat the CU pairing handshake on the
 * next connection.</p>
 */
public class SmoovKeyStore {

    private static final String TAG = "SmoovKeyStore";

    private static final String PREFS_NAME = "smoov_enc_keys";

    private final android.content.Context context;
    private final java.util.Map<String, byte[]> cache = new java.util.HashMap<>();

    public SmoovKeyStore(android.content.Context context) {
        this.context = context.getApplicationContext();
    }

    private android.content.SharedPreferences getPrefs() {
        try {
            String masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
            return EncryptedSharedPreferences.create(
                    PREFS_NAME,
                    masterKeyAlias,
                    context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize encrypted key storage", e);
        }
    }

    /**
     * Persist the AES key for a given MAC address.
     */
    public synchronized void saveKey(String macAddress, byte[] key) {
        if (macAddress == null || key == null || key.length != 16) {
            throw new IllegalArgumentException("A MAC address and 16-byte AES key are required");
        }
        getPrefs().edit().putString(macAddress, bytesToHex(key)).apply();
        cache.put(macAddress, key.clone());
        Log.d(TAG, "Key saved for configured device");
    }

    /**
     * Load the persisted AES key for a given MAC address, or null if never paired.
     */
    public synchronized byte[] loadKey(String macAddress) {
        if (macAddress == null) {
            return null;
        }
        byte[] cached = cache.get(macAddress);
        if (cached != null) {
            return cached.clone();
        }
        String hex = getPrefs().getString(macAddress, null);
        if (hex == null) return null;
        byte[] key = hexToBytes(hex);
        cache.put(macAddress, key);
        return key.clone();
    }

    /**
     * Remove a stored key (e.g. after factory reset of the SMOOV).
     */
    public synchronized void removeKey(String macAddress) {
        if (macAddress == null) {
            return;
        }
        getPrefs().edit().remove(macAddress).apply();
        cache.remove(macAddress);
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }

    private static byte[] hexToBytes(String hex) {
        if (hex.length() != 32) {
            throw new IllegalStateException("Stored AES key has an invalid length");
        }
        byte[] data = new byte[16];
        for (int i = 0; i < hex.length(); i += 2) {
            int high = Character.digit(hex.charAt(i), 16);
            int low = Character.digit(hex.charAt(i + 1), 16);
            if (high < 0 || low < 0) {
                throw new IllegalStateException("Stored AES key is not valid hexadecimal");
            }
            data[i / 2] = (byte) ((high << 4) + low);
        }
        return data;
    }
}