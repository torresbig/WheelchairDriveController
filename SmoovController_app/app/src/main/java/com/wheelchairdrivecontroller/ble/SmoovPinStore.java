package com.wheelchairdrivecontroller.ble;

import android.content.SharedPreferences;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** PIN-protected values, stored inside the Android Keystore-backed preferences. */
final class SmoovPinStore {
    private static final String SALT = "_pin_salt";
    private static final String CHECK = "_pin_check";
    private static final String FAILURES = "_pin_failures";
    private static final String RETRY_AFTER = "_pin_retry_after";
    private static final String PREFIX = "pin1:";
    private static final byte[] CHECK_VALUE = "smoov-pin-check-v1".getBytes(StandardCharsets.UTF_8);
    private static final int ITERATIONS = 210_000;
    private static final long LOCKOUT_MS = 30_000L;

    private final SharedPreferences preferences;
    private final SecureRandom random = new SecureRandom();
    private byte[] key;

    SmoovPinStore(SharedPreferences preferences) {
        this.preferences = preferences;
    }

    synchronized boolean isConfigured() {
        return preferences.contains(SALT) && preferences.contains(CHECK);
    }

    synchronized void configure(char[] pin) {
        validatePin(pin);
        if (preferences.contains(SALT) || preferences.contains(CHECK)) {
            throw new IllegalStateException("PIN ist bereits eingerichtet oder Speicher ist beschädigt");
        }
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        byte[] derived = derive(pin, salt);
        try {
            SharedPreferences.Editor editor = preferences.edit()
                    .putString(SALT, encode(salt))
                    .putString(CHECK, seal(derived, CHECK, CHECK_VALUE))
                    .putInt(FAILURES, 0)
                    .putLong(RETRY_AFTER, 0);
            for (Map.Entry<String, ?> entry : preferences.getAll().entrySet()) {
                if (!(entry.getValue() instanceof String)) {
                    throw new IllegalStateException("Gespeicherte Einrichtung hat ein unbekanntes Format");
                }
                String name = entry.getKey();
                String value = (String) entry.getValue();
                editor.putString(name, seal(derived, name, value.getBytes(StandardCharsets.UTF_8)));
            }
            if (!editor.commit()) throw new IllegalStateException("PIN-Einrichtung konnte nicht gespeichert werden");
            replaceKey(derived);
        } finally {
            Arrays.fill(derived, (byte) 0);
            Arrays.fill(salt, (byte) 0);
        }
    }

    synchronized boolean unlock(char[] pin) {
        validatePin(pin);
        lock();
        if (!isConfigured()) throw new IllegalStateException("PIN ist nicht eingerichtet");
        long retryAfter = preferences.getLong(RETRY_AFTER, 0);
        if (System.currentTimeMillis() < retryAfter) {
            throw new IllegalStateException("Zu viele Fehlversuche; bitte kurz warten");
        }
        byte[] salt = decode(preferences.getString(SALT, null));
        if (salt.length != 16) throw new IllegalStateException("PIN-Speicher ist beschädigt");
        byte[] derived = derive(pin, salt);
        try {
            byte[] check;
            try {
                check = open(derived, CHECK, preferences.getString(CHECK, null));
            } catch (AEADBadTagException e) {
                int failures = preferences.getInt(FAILURES, 0) + 1;
                long next = failures >= 5 ? System.currentTimeMillis() + LOCKOUT_MS : 0;
                if (!preferences.edit().putInt(FAILURES, failures >= 5 ? 0 : failures)
                        .putLong(RETRY_AFTER, next).commit()) {
                    throw new IllegalStateException("PIN-Fehlversuch konnte nicht gespeichert werden");
                }
                return false;
            }
            try {
                if (!Arrays.equals(check, CHECK_VALUE)) {
                    throw new IllegalStateException("PIN-Speicher ist beschädigt");
                }
            } finally {
                Arrays.fill(check, (byte) 0);
            }
            if (!preferences.edit().putInt(FAILURES, 0).putLong(RETRY_AFTER, 0).commit()) {
                throw new IllegalStateException("PIN-Status konnte nicht gespeichert werden");
            }
            replaceKey(derived);
            return true;
        } finally {
            Arrays.fill(derived, (byte) 0);
            Arrays.fill(salt, (byte) 0);
        }
    }

    synchronized void put(String name, String value) {
        requireUnlocked();
        if (!preferences.edit().putString(name,
                seal(key, name, value.getBytes(StandardCharsets.UTF_8))).commit()) {
            throw new IllegalStateException("Einrichtung konnte nicht gespeichert werden");
        }
    }

    synchronized String get(String name) {
        requireUnlocked();
        String value = preferences.getString(name, null);
        if (value == null) return null;
        try {
            byte[] plain = open(key, name, value);
            try {
                return new String(plain, StandardCharsets.UTF_8);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        } catch (AEADBadTagException e) {
            throw new IllegalStateException("Gespeicherte Einrichtung ist beschädigt", e);
        }
    }

    synchronized void lock() {
        if (key != null) Arrays.fill(key, (byte) 0);
        key = null;
    }

    synchronized void remove(String name) {
        requireUnlocked();
        if (!preferences.edit().remove(name).commit()) {
            throw new IllegalStateException("Gespeicherter Schlüssel konnte nicht entfernt werden");
        }
    }

    synchronized void reset() {
        if (!preferences.edit().clear().commit()) {
            throw new IllegalStateException("Einrichtung konnte nicht gelöscht werden");
        }
        lock();
    }

    private void replaceKey(byte[] newKey) {
        lock();
        key = newKey.clone();
    }

    private void requireUnlocked() {
        if (key == null) throw new IllegalStateException("Einrichtung ist gesperrt");
    }

    private static void validatePin(char[] pin) {
        if (pin == null || pin.length != 4) throw new IllegalArgumentException("PIN muss vier Ziffern haben");
        for (char c : pin) {
            if (c < '0' || c > '9') throw new IllegalArgumentException("PIN muss vier Ziffern haben");
        }
    }

    private static byte[] derive(char[] pin, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(pin, salt, ITERATIONS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PIN-Schlüsselableitung fehlgeschlagen", e);
        } finally {
            spec.clearPassword();
        }
    }

    private String seal(byte[] secret, String name, byte[] plain) {
        byte[] iv = new byte[12];
        random.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plain);
            byte[] combined = Arrays.copyOf(iv, iv.length + encrypted.length);
            System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
            return PREFIX + encode(combined);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Einrichtung konnte nicht verschlüsselt werden", e);
        }
    }

    private static byte[] open(byte[] secret, String name, String encoded) throws AEADBadTagException {
        if (encoded == null || !encoded.startsWith(PREFIX)) {
            throw new IllegalStateException("PIN-Speicher hat ein ungültiges Format");
        }
        byte[] data = decode(encoded.substring(PREFIX.length()));
        if (data.length < 28) throw new IllegalStateException("PIN-Speicher ist beschädigt");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(secret, "AES"),
                    new GCMParameterSpec(128, data, 0, 12));
            cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(data, 12, data.length - 12);
        } catch (AEADBadTagException e) {
            throw e;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Einrichtung konnte nicht entschlüsselt werden", e);
        }
    }

    private static String encode(byte[] bytes) {
        return Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    private static byte[] decode(String value) {
        if (value == null) throw new IllegalStateException("PIN-Speicher ist beschädigt");
        try {
            return Base64.decode(value, Base64.NO_WRAP);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("PIN-Speicher ist beschädigt", e);
        }
    }
}
