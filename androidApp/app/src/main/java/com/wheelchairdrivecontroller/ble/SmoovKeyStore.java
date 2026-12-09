package com.wheelchairdrivecontroller.ble;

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

    private static final String PREFS_NAME = "smoov_enc_keys_no_pin";

    private final android.content.Context context;
    private final android.content.SharedPreferences suppliedPrefs;
    private final android.content.SharedPreferences suppliedOldPrefs;
    private final java.util.Map<String, byte[]> cache = new java.util.HashMap<>();
    private SmoovPinStore pinStore;

    public SmoovKeyStore(android.content.Context context) {
        this(context, null);
    }

    SmoovKeyStore(android.content.Context context, android.content.SharedPreferences suppliedPrefs) {
        this(context, suppliedPrefs, null);
    }

    SmoovKeyStore(android.content.Context context, android.content.SharedPreferences suppliedPrefs,
                  android.content.SharedPreferences suppliedOldPrefs) {
        this.context = context.getApplicationContext();
        this.suppliedPrefs = suppliedPrefs;
        this.suppliedOldPrefs = suppliedOldPrefs;
    }

    private android.content.SharedPreferences getPrefs() {
        if (suppliedPrefs != null) return suppliedPrefs;
        return encryptedPrefs(PREFS_NAME);
    }

    private android.content.SharedPreferences encryptedPrefs(String name) {
        try {
            String masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC);
            return EncryptedSharedPreferences.create(
                    name,
                    masterKeyAlias,
                    context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize encrypted key storage", e);
        }
    }

    private SmoovPinStore pinStore() {
        if (pinStore == null) pinStore = new SmoovPinStore(getPrefs());
        return pinStore;
    }

    public synchronized boolean isPinConfigured() {
        return pinStore().isConfigured();
    }

    public synchronized void configurePin(char[] pin) {
        pinStore().configure(pin);
        cache.clear();
    }

    public synchronized boolean unlockPin(char[] pin) {
        return pinStore().unlock(pin);
    }

    public synchronized void lock() {
        cache.clear();
        if (pinStore != null) pinStore.lock();
    }

    public synchronized void reset() {
        if (isPinConfigured()) {
            pinStore().reset();
        } else if (!getPrefs().edit().clear().commit()) {
            throw new IllegalStateException("Einrichtung konnte nicht gelöscht werden");
        }
        cache.clear();
    }

    private void putValue(String name, String value) {
        if (isPinConfigured()) {
            pinStore().put(name, value);
        } else if (!getPrefs().edit().putString(name, value).commit()) {
            throw new IllegalStateException("Einrichtung konnte nicht gespeichert werden");
        }
    }

    private String getValue(String name) {
        return isPinConfigured() ? pinStore().get(name) : getPrefs().getString(name, null);
    }

    public synchronized void saveDeviceAddress(String address) {
        putValue("_device_address", address);
    }

    public synchronized String loadDeviceAddress() {
        return getValue("_device_address");
    }

    public synchronized void saveControlAddress(String powerAddress, String controlAddress) {
        putValue("_control_address:" + powerAddress, controlAddress);
    }

    public synchronized String loadControlAddress(String powerAddress) {
        return getValue("_control_address:" + powerAddress);
    }

    public synchronized void removePersonalData() {
        try {
            removePersonalDataFrom(getPrefs());
            java.io.File oldFile = new java.io.File(context.getApplicationInfo().dataDir,
                    "shared_prefs/smoov_enc_keys.xml");
            if (suppliedOldPrefs != null) removePersonalDataFrom(suppliedOldPrefs);
            else if (oldFile.exists()) removePersonalDataFrom(encryptedPrefs("smoov_enc_keys"));
        } catch (SecurityException e) {
            throw new IllegalStateException("Persönliche Daten konnten nicht gelöscht werden", e);
        }
    }

    static void removePersonalDataFrom(android.content.SharedPreferences prefs) {
        if (prefs.contains("_personal_data") && !prefs.edit().remove("_personal_data").commit()) {
            throw new IllegalStateException("Persönliche Daten konnten nicht gelöscht werden");
        }
    }

    public synchronized void saveDriveProfile(String powerAddress, int profile, byte[] settings) {
        if (powerAddress == null || profile < 2 || profile > 5 || settings == null || settings.length != 11) {
            throw new IllegalArgumentException("Ungültige Geräteadresse oder Fahrprofildaten");
        }
        putValue("_drive_profile:" + powerAddress + ":" + profile,
                android.util.Base64.encodeToString(settings, android.util.Base64.NO_WRAP));
    }

    public synchronized byte[] loadDriveProfile(String powerAddress, int profile) {
        if (powerAddress == null || profile < 2 || profile > 5) {
            throw new IllegalArgumentException("Ungültige Geräteadresse oder Fahrprofil");
        }
        String value = getValue("_drive_profile:" + powerAddress + ":" + profile);
        if (value == null) return null;
        try {
            byte[] settings = android.util.Base64.decode(value, android.util.Base64.NO_WRAP);
            if (settings.length != 11) throw new IllegalStateException("Gespeichertes Fahrprofil ist beschädigt");
            return settings;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Gespeichertes Fahrprofil ist beschädigt", e);
        }
    }

    /**
     * Persist the AES key for a given MAC address.
     */
    public synchronized void saveKey(String macAddress, byte[] key) {
        if (macAddress == null || key == null || key.length != 16) {
            throw new IllegalArgumentException("A MAC address and 16-byte AES key are required");
        }
        if (isPinConfigured()) {
            pinStore().put(macAddress, bytesToHex(key));
        } else if (!getPrefs().edit().putString(macAddress, bytesToHex(key)).commit()) {
            throw new IllegalStateException("Key konnte nicht gespeichert werden");
        }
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
        String hex = isPinConfigured() ? pinStore().get(macAddress) : getPrefs().getString(macAddress, null);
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
        if (isPinConfigured()) {
            pinStore().remove(macAddress);
        } else if (!getPrefs().edit().remove(macAddress).commit()) {
            throw new IllegalStateException("Key konnte nicht entfernt werden");
        }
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