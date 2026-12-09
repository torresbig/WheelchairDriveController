package com.wheelchairdrivecontroller.ble;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class SmoovPinStoreTest {
    @Test
    public void noPinStoreRestoresSetupAndProfilesWithoutTouchingOldPinData() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences oldPrefs = context.getSharedPreferences("old-pin-setup", Context.MODE_PRIVATE);
        SharedPreferences newPrefs = context.getSharedPreferences("new-no-pin-setup", Context.MODE_PRIVATE);
        oldPrefs.edit().clear().commit();
        newPrefs.edit().clear().commit();
        SmoovPinStore oldVault = new SmoovPinStore(oldPrefs);
        oldVault.configure("1234".toCharArray());
        oldVault.put("_device_address", "old-device");
        oldVault.lock();

        SmoovKeyStore store = new SmoovKeyStore(context, newPrefs);
        byte[] settings = {40, 4, 87, 38, 22, 45, 16, 0, 50, 0, 85};
        store.saveDeviceAddress("new-device");
        store.saveControlAddress("new-device", "control");
        store.saveKey("PU:new-device", new byte[16]);
        store.saveDriveProfile("new-device", 3, settings);

        SmoovKeyStore restarted = new SmoovKeyStore(context, newPrefs);
        assertFalse(restarted.isPinConfigured());
        assertEquals("new-device", restarted.loadDeviceAddress());
        assertEquals("control", restarted.loadControlAddress("new-device"));
        assertArrayEquals(new byte[16], restarted.loadKey("PU:new-device"));
        assertArrayEquals(settings, restarted.loadDriveProfile("new-device", 3));
        assertTrue(oldVault.unlock("1234".toCharArray()));
        assertEquals("old-device", oldVault.get("_device_address"));
    }

    @Test
    public void noPinStoreReportsFailedWrites() {
        SharedPreferences prefs = org.mockito.Mockito.mock(SharedPreferences.class);
        SharedPreferences.Editor editor = org.mockito.Mockito.mock(SharedPreferences.Editor.class);
        org.mockito.Mockito.when(prefs.edit()).thenReturn(editor);
        org.mockito.Mockito.when(editor.putString(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(editor);
        org.mockito.Mockito.when(editor.commit()).thenReturn(false);
        SmoovKeyStore store = new SmoovKeyStore(RuntimeEnvironment.getApplication(), prefs);
        try {
            store.saveDeviceAddress("device");
            fail("failed write accepted");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("gespeichert"));
        }
    }

    @Test
    public void profilesAreEncryptedSeparatedByDeviceAndRestoredAfterUnlock() throws Exception {
        SharedPreferences prefs = RuntimeEnvironment.getApplication()
                .getSharedPreferences("pin-drive-profiles", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        SmoovPinStore vault = new SmoovPinStore(prefs);
        vault.configure("1234".toCharArray());
        SmoovKeyStore store = new SmoovKeyStore(RuntimeEnvironment.getApplication());
        java.lang.reflect.Field field = SmoovKeyStore.class.getDeclaredField("pinStore");
        field.setAccessible(true);
        field.set(store, vault);
        byte[] settings = {40, 4, 87, 38, 22, 45, 16, 0, 50, 0, 85};
        store.saveDriveProfile("device-a", 3, settings);
        assertNotEquals(android.util.Base64.encodeToString(settings, android.util.Base64.NO_WRAP),
                prefs.getString("_drive_profile:device-a:3", null));
        assertNull(store.loadDriveProfile("device-a", 2));
        assertNull(store.loadDriveProfile("device-b", 3));
        store.lock();
        try {
            store.loadDriveProfile("device-a", 3);
            fail("locked vault returned profile");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("gesperrt"));
        }
        assertTrue(store.unlockPin("1234".toCharArray()));
        assertArrayEquals(settings, store.loadDriveProfile("device-a", 3));
        vault.put("_drive_profile:device-a:2", "invalid");
        try {
            store.loadDriveProfile("device-a", 2);
            fail("invalid profile accepted");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("beschädigt"));
        }
        store.reset();
    }

    @Test
    public void personalDataIsEncryptedAndRequiresPinAfterRestart() {
        SharedPreferences prefs = RuntimeEnvironment.getApplication()
                .getSharedPreferences("pin-personal-data", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        SmoovPinStore vault = new SmoovPinStore(prefs);
        vault.configure("1234".toCharArray());
        String data = "{\"firstname\":\"Beispiel\"}";
        vault.put("_personal_data", data);
        assertNotEquals(data, prefs.getString("_personal_data", null));
        vault.lock();
        SmoovPinStore restarted = new SmoovPinStore(prefs);
        assertFalse(restarted.unlock("9999".toCharArray()));
        assertTrue(restarted.unlock("1234".toCharArray()));
        assertEquals(data, restarted.get("_personal_data"));
        restarted.put("_device_address", "device");
        restarted.lock();
        SmoovKeyStore.removePersonalDataFrom(prefs);
        assertFalse(prefs.contains("_personal_data"));
        assertTrue(restarted.unlock("1234".toCharArray()));
        assertEquals("device", restarted.get("_device_address"));
    }

    @Test
    public void personalDataRemovalPreservesOtherCurrentValuesAndReportsFailure() {
        SharedPreferences prefs = RuntimeEnvironment.getApplication()
                .getSharedPreferences("no-pin-personal-removal", Context.MODE_PRIVATE);
        prefs.edit().clear().putString("_personal_data", "data")
                .putString("_device_address", "device").commit();
        SmoovKeyStore.removePersonalDataFrom(prefs);
        assertFalse(prefs.contains("_personal_data"));
        assertEquals("device", prefs.getString("_device_address", null));
        SharedPreferences broken = org.mockito.Mockito.mock(SharedPreferences.class);
        SharedPreferences.Editor editor = org.mockito.Mockito.mock(SharedPreferences.Editor.class);
        org.mockito.Mockito.when(broken.contains("_personal_data")).thenReturn(true);
        org.mockito.Mockito.when(broken.edit()).thenReturn(editor);
        org.mockito.Mockito.when(editor.remove("_personal_data")).thenReturn(editor);
        try {
            SmoovKeyStore.removePersonalDataFrom(broken);
            fail("failed removal accepted");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("gelöscht"));
        }
    }

    @Test
    public void removesPersonalDataFromBothStoresWithoutRemovingSetup() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences current = context.getSharedPreferences("removal-current", Context.MODE_PRIVATE);
        SharedPreferences old = context.getSharedPreferences("removal-old", Context.MODE_PRIVATE);
        current.edit().clear().putString("_personal_data", "current")
                .putString("_device_address", "current-device").commit();
        old.edit().clear().commit();
        SmoovPinStore vault = new SmoovPinStore(old);
        vault.configure("1234".toCharArray());
        vault.put("_personal_data", "old");
        vault.put("_device_address", "old-device");
        vault.lock();
        new SmoovKeyStore(context, current, old).removePersonalData();
        assertFalse(current.contains("_personal_data"));
        assertFalse(old.contains("_personal_data"));
        assertEquals("current-device", current.getString("_device_address", null));
        assertTrue(vault.unlock("1234".toCharArray()));
        assertEquals("old-device", vault.get("_device_address"));
    }

    @Test
    public void migratesExistingKeysAndRequiresCorrectPinAfterRestart() {
        SharedPreferences prefs = RuntimeEnvironment.getApplication()
                .getSharedPreferences("pin-migration", Context.MODE_PRIVATE);
        prefs.edit().clear().putString("CU:test", "0123456789ABCDEF0123456789ABCDEF").commit();
        SmoovPinStore vault = new SmoovPinStore(prefs);
        vault.configure("1234".toCharArray());
        assertNotEquals("0123456789ABCDEF0123456789ABCDEF", prefs.getString("CU:test", null));
        vault.put("_device_address", "example");
        vault.lock();
        try {
            vault.get("CU:test");
            fail("locked vault returned a key");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("gesperrt"));
        }
        SmoovPinStore restarted = new SmoovPinStore(prefs);
        assertFalse(restarted.unlock("9999".toCharArray()));
        assertTrue(restarted.unlock("1234".toCharArray()));
        assertEquals("0123456789ABCDEF0123456789ABCDEF", restarted.get("CU:test"));
        assertEquals("example", restarted.get("_device_address"));
    }

    @Test
    public void rejectsWrongLengthAndTemporarilyLocksAfterFailedAttempts() {
        SharedPreferences prefs = RuntimeEnvironment.getApplication()
                .getSharedPreferences("pin-lockout", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        SmoovPinStore vault = new SmoovPinStore(prefs);
        try {
            vault.configure("123".toCharArray());
            fail("short PIN accepted");
        } catch (IllegalArgumentException expected) {
            assertFalse(vault.isConfigured());
        }
        vault.configure("1234".toCharArray());
        vault.lock();
        for (int i = 0; i < 5; i++) assertFalse(vault.unlock("0000".toCharArray()));
        try {
            new SmoovPinStore(prefs).unlock("1234".toCharArray());
            fail("lockout ignored");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Fehlversuche"));
        }
        vault.reset();
        assertFalse(vault.isConfigured());
    }
}
