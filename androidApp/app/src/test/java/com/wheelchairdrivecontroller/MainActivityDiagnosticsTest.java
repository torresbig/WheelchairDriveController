package com.wheelchairdrivecontroller;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.Spinner;
import androidx.appcompat.app.AlertDialog;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowDialog;

import java.lang.reflect.Method;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Map;

import com.wheelchairdrivecontroller.ble.SmoovBleController;
import com.wheelchairdrivecontroller.ble.SmoovKeyStore;
import com.wheelchairdrivecontroller.ble.SmoovDriveSettings;
import com.google.android.material.bottomnavigation.BottomNavigationView;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "de")
@LooperMode(LooperMode.Mode.PAUSED)
public class MainActivityDiagnosticsTest {
    @Test
    public void signalSettingsOpenWithoutChangingSpeedUnitAndRequireThresholds() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        ((BottomNavigationView) activity.findViewById(R.id.bottomNavigation))
                .setSelectedItemId(R.id.navSettings);
        activity.getSharedPreferences("signal_thresholds", 0).edit().clear().commit();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        controllerField.set(activity, controller);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(activity.getString(R.string.signal_settings_off),
                ((Button) activity.findViewById(R.id.btnSignalMonitor)).getText().toString());
        assertEquals(activity.getString(R.string.signal_unavailable) + "\n"
                        + activity.getString(R.string.signal_disabled),
                ((TextView) activity.findViewById(R.id.tvControlSignal)).getText().toString());
        verify(controller, never()).readControlSignal(any());
        assertTrue(activity.findViewById(R.id.btnSignalMonitor).performClick());
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        shadowOf(Looper.getMainLooper()).idle();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        assertTrue(dialog.isShowing());
        assertTrue(!SmoovSignalService.Companion.getActive());
        dialog.dismiss();
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void signalMonitoringCanBeDisabledFromSettings() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        ((BottomNavigationView) activity.findViewById(R.id.bottomNavigation))
                .setSelectedItemId(R.id.navSettings);
        Field active = SmoovSignalService.class.getDeclaredField("active");
        Field stopping = SmoovSignalService.class.getDeclaredField("stopping");
        active.setAccessible(true);
        stopping.setAccessible(true);
        try {
            active.setBoolean(null, true);
            Field tick = MainActivity.class.getDeclaredField("signalUiTick");
            tick.setAccessible(true);
            ((Runnable) tick.get(activity)).run();
            assertEquals(activity.getString(R.string.signal_settings_on),
                    ((Button) activity.findViewById(R.id.btnSignalMonitor)).getText().toString());
            activity.findViewById(R.id.btnSignalMonitor).performClick();
            AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(!SmoovSignalService.Companion.getActive());
            assertEquals(activity.getString(R.string.signal_settings_off),
                    ((Button) activity.findViewById(R.id.btnSignalMonitor)).getText().toString());
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(activity.getString(R.string.signal_unavailable) + "\n"
                            + activity.getString(R.string.signal_disabled),
                    ((TextView) activity.findViewById(R.id.tvControlSignal)).getText().toString());
        } finally {
            active.setBoolean(null, false);
            stopping.setBoolean(null, false);
            lifecycle.destroy();
        }
    }

    @Test
    public void signalIsMeasuredWithoutEnablingAutomation() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        Field tickField = MainActivity.class.getDeclaredField("signalUiTick");
        controllerField.setAccessible(true);
        tickField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isControlEndpointConnected()).thenReturn(true);
        controllerField.set(activity, controller);
        try {
            ((Runnable) tickField.get(activity)).run();
            ArgumentCaptor<SmoovBleController.SignalCallback> callback =
                    ArgumentCaptor.forClass(SmoovBleController.SignalCallback.class);
            verify(controller).readControlSignal(callback.capture());
            callback.getValue().onSignal(-73);
            assertEquals(activity.getString(R.string.signal_value, -73) + "\n"
                            + activity.getString(R.string.signal_disabled),
                    ((TextView) activity.findViewById(R.id.tvControlSignal)).getText().toString());
            verify(controller, never()).stop32(anyBoolean());
            verify(controller, never()).wakeControlUnit32();

            callback.getValue().onSignalUnavailable("test failure");
            assertTrue(((TextView) activity.findViewById(R.id.tvControlSignal)).getText().toString()
                    .contains(activity.getString(R.string.signal_unavailable)));

            when(controller.isControlEndpointConnected()).thenReturn(false);
            ((Runnable) tickField.get(activity)).run();
            callback.getValue().onSignal(-60);
            assertTrue(((TextView) activity.findViewById(R.id.tvControlSignal)).getText().toString()
                    .contains(activity.getString(R.string.signal_unavailable)));
        } finally {
            controllerField.set(activity, original);
            lifecycle.destroy();
        }
    }

    @Test
    public void activeMonitoringUsesServiceMeasurementsWithoutAnotherRead() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        Field tickField = MainActivity.class.getDeclaredField("signalUiTick");
        Field active = SmoovSignalService.class.getDeclaredField("active");
        Field rssi = SmoovSignalService.class.getDeclaredField("rssi");
        Field rssiAt = SmoovSignalService.class.getDeclaredField("rssiAt");
        controllerField.setAccessible(true);
        tickField.setAccessible(true);
        active.setAccessible(true);
        rssi.setAccessible(true);
        rssiAt.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        controllerField.set(activity, controller);
        try {
            active.setBoolean(null, true);
            rssi.set(null, -68);
            rssiAt.setLong(null, android.os.SystemClock.elapsedRealtime());
            ((Runnable) tickField.get(activity)).run();
            assertTrue(((TextView) activity.findViewById(R.id.tvControlSignal)).getText().toString()
                    .contains(activity.getString(R.string.signal_value, -68)));
            verify(controller, never()).readControlSignal(any());
        } finally {
            active.setBoolean(null, false);
            rssi.set(null, null);
            rssiAt.setLong(null, -1);
            controllerField.set(activity, original);
            lifecycle.destroy();
        }
    }

    @Test
    @Config(sdk = 32)
    public void savedThresholdsDoNotAutomaticallyEnableMonitoring() throws Exception {
        android.content.SharedPreferences prefs = org.robolectric.RuntimeEnvironment.getApplication()
                .getSharedPreferences("signal_thresholds", 0);
        prefs.edit().putInt("standby", -95).putInt("warning", -85).putInt("recovery", -75).commit();
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        ((BottomNavigationView) activity.findViewById(R.id.bottomNavigation))
                .setSelectedItemId(R.id.navSettings);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(!SmoovSignalService.Companion.getActive());
        assertEquals(activity.getString(R.string.signal_settings_off),
                ((Button) activity.findViewById(R.id.btnSignalMonitor)).getText().toString());
        prefs.edit().clear().commit();
        lifecycle.destroy();
    }

    @Test
    @Config(sdk = 32)
    public void validSavedThresholdsCanBeEnabledExplicitly() throws Exception {
        android.content.SharedPreferences prefs = org.robolectric.RuntimeEnvironment.getApplication()
                .getSharedPreferences("signal_thresholds", 0);
        prefs.edit().putInt("standby", -95).putInt("warning", -85).putInt("recovery", -75).commit();
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        ((BottomNavigationView) activity.findViewById(R.id.bottomNavigation))
                .setSelectedItemId(R.id.navSettings);
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        Field ready = MainActivity.class.getDeclaredField("storedSetupReady");
        Field active = SmoovSignalService.class.getDeclaredField("active");
        Field stopping = SmoovSignalService.class.getDeclaredField("stopping");
        Field shared = SmoovSignalService.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        ready.setAccessible(true);
        active.setAccessible(true);
        stopping.setAccessible(true);
        shared.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isControlUnitReadyForCommands()).thenReturn(true);
        controllerField.set(activity, controller);
        ready.setBoolean(activity, true);
        try {
            activity.findViewById(R.id.btnSignalMonitor).performClick();
            AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
            shadowOf(Looper.getMainLooper()).idle();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(String.valueOf(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()),
                    SmoovSignalService.Companion.getActive());
            assertEquals(activity.getString(R.string.signal_settings_on),
                    ((Button) activity.findViewById(R.id.btnSignalMonitor)).getText().toString());
            assertTrue(SmoovSignalService.Companion.stop(activity));
        } finally {
            SmoovSignalService.Companion.clearInterruption(activity);
            active.setBoolean(null, false);
            stopping.setBoolean(null, false);
            shared.set(null, null);
            controllerField.set(activity, original);
            prefs.edit().clear().commit();
            lifecycle.destroy();
        }
    }

    @Test
    @Config(sdk = 32)
    public void languageChangeRequiresConfirmationAndSelectsEnglish() {
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.getEmptyLocaleList());
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        activity.findViewById(R.id.btnLanguage).performClick();
        AlertDialog choices = (AlertDialog) ShadowDialog.getLatestDialog();
        choices.getListView().performItemClick(choices.getListView().getChildAt(1), 1,
                choices.getListView().getItemIdAtPosition(1));
        AlertDialog warning = (AlertDialog) ShadowDialog.getLatestDialog();
        assertTrue(((TextView) warning.findViewById(android.R.id.message)).getText()
                .toString().contains("Verbindung getrennt"));
        warning.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        assertTrue(androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().isEmpty());

        activity.findViewById(R.id.btnLanguage).performClick();
        choices = (AlertDialog) ShadowDialog.getLatestDialog();
        choices.getListView().performItemClick(choices.getListView().getChildAt(1), 1,
                choices.getListView().getItemIdAtPosition(1));
        warning = (AlertDialog) ShadowDialog.getLatestDialog();
        warning.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("en", androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().get(0).getLanguage());
        lifecycle.destroy();
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.getEmptyLocaleList());
    }

    @Test
    @Config(sdk = 34)
    public void languageChangeOnCurrentAndroid() {
        languageChangeRequiresConfirmationAndSelectsEnglish();
    }

    @Test
    @Config(sdk = 32)
    public void languageCanBeChangedBackToGermanAndSurvivesActivityRecreation() {
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.forLanguageTags("en"));
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        activity.findViewById(R.id.btnLanguage).performClick();
        AlertDialog choices = (AlertDialog) ShadowDialog.getLatestDialog();
        choices.getListView().performItemClick(choices.getListView().getChildAt(0), 0,
                choices.getListView().getItemIdAtPosition(0));
        AlertDialog warning = (AlertDialog) ShadowDialog.getLatestDialog();
        warning.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        lifecycle.destroy();

        ActivityController<MainActivity> recreated = Robolectric.buildActivity(MainActivity.class).setup();
        assertEquals("de", androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().get(0).getLanguage());
        assertEquals("Menü", ((Button) recreated.get().findViewById(R.id.btnOpenSettings)).getText().toString());
        recreated.destroy();
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.getEmptyLocaleList());
    }

    @Test
    @Config(qualifiers = "en")
    public void englishShowsTranslatedControlsAndSafetyWarning() {
        androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
                androidx.core.os.LocaleListCompat.getEmptyLocaleList());
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        assertEquals("Menu", ((Button) activity.findViewById(R.id.btnOpenSettings)).getText().toString());
        assertEquals("Controls disconnected",
                ((TextView) activity.findViewById(R.id.tvCockpitStatus)).getText().toString());
        activity.findViewById(R.id.btnOpenSettings).performClick();
        assertEquals("Language", ((Button) activity.findViewById(R.id.btnLanguage)).getText().toString());
        assertTrue(activity.getString(R.string.drive_safety_warning).contains("not an emergency stop"));
        assertTrue(activity.getString(R.string.repair_control_warning).contains("previous pairing"));
        lifecycle.destroy();
    }

    @Test
    public void profileSwitchRequiresKnownSnapshotAndConfirmation() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.hasDriveProfileSnapshot(3)).thenReturn(true);
        when(controller.switchDriveProfile(3)).thenReturn(true);
        controllerField.set(activity, controller);
        Field profile = MainActivity.class.getDeclaredField("currentProfile");
        profile.setAccessible(true);
        profile.setInt(activity, 5);
        activity.findViewById(R.id.tvCockpitProfile).performClick();
        AlertDialog choices = (AlertDialog) ShadowDialog.getLatestDialog();
        choices.getListView().performItemClick(choices.getListView().getChildAt(0), 0,
                choices.getListView().getItemIdAtPosition(0));
        AlertDialog confirmation = (AlertDialog) ShadowDialog.getLatestDialog();
        confirmation.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller, never()).switchDriveProfile(anyInt());

        activity.findViewById(R.id.tvCockpitProfile).performClick();
        choices = (AlertDialog) ShadowDialog.getLatestDialog();
        choices.getListView().performItemClick(choices.getListView().getChildAt(0), 0,
                choices.getListView().getItemIdAtPosition(0));
        confirmation = (AlertDialog) ShadowDialog.getLatestDialog();
        confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller).switchDriveProfile(3);
        assertEquals(-1, profile.getInt(activity));
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void batteryRefreshesAndBecomesUnavailableWhenNoNewMeasurementArrives() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        shadowOf(Looper.getMainLooper()).idle();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isAesCommunicationReady()).thenReturn(true);
        when(controller.readBattery()).thenReturn(true);
        controllerField.set(activity, controller);
        Field callbackField = MainActivity.class.getDeclaredField("callback");
        callbackField.setAccessible(true);
        ((SmoovBleController.StatusCallback) callbackField.get(activity)).onSocUpdate(60, 30);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(((TextView) activity.findViewById(R.id.tvCockpitBattery)).getText().toString().contains("60%"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60));
        verify(controller, times(1)).readBattery();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        assertEquals("Akku: --", ((TextView) activity.findViewById(R.id.tvCockpitBattery)).getText().toString());
        lifecycle.pause();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2));
        verify(controller, times(1)).readBattery();
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void profileRefreshesAndBecomesUnavailableWithoutNewReading() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        shadowOf(Looper.getMainLooper()).idle();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isAesCommunicationReady()).thenReturn(true);
        controllerField.set(activity, controller);
        for (String name : new String[]{"speedMonitorAttempted", "ledReadAttempted"}) {
            Field flag = MainActivity.class.getDeclaredField(name);
            flag.setAccessible(true);
            flag.setBoolean(activity, true);
        }
        Field callbackField = MainActivity.class.getDeclaredField("callback");
        callbackField.setAccessible(true);
        ((SmoovBleController.StatusCallback) callbackField.get(activity))
                .onDriveSettingsRead(3, new SmoovDriveSettings(new byte[11]));
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("Profil: ECO", ((TextView) activity.findViewById(R.id.tvCockpitProfile)).getText().toString());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60));
        verify(controller, times(1)).readDriveSettings();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        assertEquals("Profil: --", ((TextView) activity.findViewById(R.id.tvCockpitProfile)).getText().toString());
        lifecycle.pause();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2));
        verify(controller, times(1)).readDriveSettings();
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void automaticReconnectStopsAfterTenFailedAttemptsAndShowsError() throws Exception {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                .grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN,
                        android.Manifest.permission.BLUETOOTH_CONNECT);
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        shadowOf(Looper.getMainLooper()).idle();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        controllerField.set(activity, controller);
        for (String name : new String[]{"foreground", "pinUnlocked", "autoConnectRequested"}) {
            Field field = MainActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setBoolean(activity, true);
        }
        Field address = MainActivity.class.getDeclaredField("reconnectAddress");
        address.setAccessible(true);
        address.set(activity, "02:00:00:00:00:01");
        Method schedule = MainActivity.class.getDeclaredMethod("scheduleReconnect");
        schedule.setAccessible(true);
        schedule.invoke(activity);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60));
        verify(controller, times(10)).connect("02:00:00:00:00:01");
        assertTrue(((TextView) activity.findViewById(R.id.tvWorkflow)).getText()
                .toString().contains("Wiederverbindung fehlgeschlagen"));
        assertTrue(((TextView) activity.findViewById(R.id.tvCockpitStatus)).getText()
                .toString().contains("Wiederverbindung fehlgeschlagen"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        verify(controller, times(10)).connect("02:00:00:00:00:01");
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void manualDisconnectCancelsPendingReconnect() throws Exception {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                .grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN,
                        android.Manifest.permission.BLUETOOTH_CONNECT);
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        shadowOf(Looper.getMainLooper()).idle();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.CONNECTED);
        controllerField.set(activity, controller);
        for (String name : new String[]{"foreground", "pinUnlocked", "autoConnectRequested", "autoControlRequested"}) {
            Field field = MainActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setBoolean(activity, true);
        }
        Field address = MainActivity.class.getDeclaredField("reconnectAddress");
        address.setAccessible(true);
        address.set(activity, "02:00:00:00:00:01");
        Method schedule = MainActivity.class.getDeclaredMethod("scheduleReconnect");
        schedule.setAccessible(true);
        schedule.invoke(activity);
        Button connect = activity.findViewById(R.id.btnConnect);
        connect.setEnabled(true);
        connect.performClick();
        verify(controller).disconnect();
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        Field callbackField = MainActivity.class.getDeclaredField("callback");
        callbackField.setAccessible(true);
        ((SmoovBleController.StatusCallback) callbackField.get(activity))
                .onConnectionStateChanged(SmoovBleController.ConnectionState.DISCONNECTED);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        verify(controller, never()).connect(anyString());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void cockpitDisconnectWaitsForConfirmedStandbyAndTimeoutKeepsConnection() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.CONNECTED);
        when(controller.isControlUnitReadyForCommands()).thenReturn(true);
        when(controller.getControlUnitSystemMode()).thenReturn(1);
        when(controller.stop32(true)).thenReturn(true);
        controllerField.set(activity, controller);
        Method update = MainActivity.class.getDeclaredMethod("updateDriveControls");
        update.setAccessible(true);
        update.invoke(activity);
        activity.findViewById(R.id.btnCockpitConnection).performClick();
        verify(controller).stop32(true);
        verify(controller, never()).disconnect();
        assertTrue(!activity.findViewById(R.id.btnSpeedUp).isEnabled());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16));
        verify(controller, never()).disconnect();
        assertEquals(activity.getString(R.string.standby_disconnect_failed),
                ((TextView) activity.findViewById(R.id.tvCockpitStatus)).getText().toString());

        activity.findViewById(R.id.btnCockpitConnection).performClick();
        when(controller.isControlUnitInStandby()).thenReturn(true);
        Field callback = MainActivity.class.getDeclaredField("callback");
        callback.setAccessible(true);
        ((SmoovBleController.StatusCallback) callback.get(activity)).onWorkflowStatus("standby");
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller, times(1)).disconnect();
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        ((SmoovBleController.StatusCallback) callback.get(activity))
                .onConnectionStateChanged(SmoovBleController.ConnectionState.DISCONNECTED);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30));
        verify(controller, never()).connect(anyString());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void cockpitDisconnectRejectsUnknownModeAndHandlesAlreadyStandby() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.CONNECTED);
        when(controller.isControlUnitReadyForCommands()).thenReturn(true);
        when(controller.getControlUnitSystemMode()).thenReturn(-1);
        controllerField.set(activity, controller);
        Method update = MainActivity.class.getDeclaredMethod("updateDriveControls");
        update.setAccessible(true);
        update.invoke(activity);
        activity.findViewById(R.id.btnCockpitConnection).performClick();
        verify(controller, never()).stop32(anyBoolean());
        verify(controller, never()).disconnect();
        when(controller.getControlUnitSystemMode()).thenReturn(1);
        when(controller.stop32(true)).thenReturn(false);
        activity.findViewById(R.id.btnCockpitConnection).performClick();
        verify(controller).stop32(true);
        verify(controller, never()).disconnect();
        when(controller.getControlUnitSystemMode()).thenReturn(2);
        activity.findViewById(R.id.btnCockpitConnection).performClick();
        verify(controller).disconnect();
        verify(controller, times(1)).stop32(true);
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void reconnectTimeoutCancelsRetryAndDoesNotWakeLater() throws Exception {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                .grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN,
                        android.Manifest.permission.BLUETOOTH_CONNECT);
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        SmoovKeyStore store = mock(SmoovKeyStore.class);
        when(controller.getKeyStore()).thenReturn(store);
        when(store.loadDeviceAddress()).thenReturn("02:00:00:00:00:01");
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        when(controller.connect(anyString())).thenReturn(true);
        controllerField.set(activity, controller);
        for (String name : new String[]{"manualDisconnected", "storedSetupReady", "pinUnlocked"}) {
            Field field = MainActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            field.setBoolean(activity, true);
        }
        Method update = MainActivity.class.getDeclaredMethod("updateDriveControls");
        update.setAccessible(true);
        update.invoke(activity);
        activity.findViewById(R.id.btnCockpitConnection).performClick();
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.CONNECTED);
        Field foreground = MainActivity.class.getDeclaredField("foreground");
        foreground.setAccessible(true);
        foreground.setBoolean(activity, false);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61));
        verify(controller).disconnect();
        assertEquals(activity.getString(R.string.reconnect_wake_failed),
                ((TextView) activity.findViewById(R.id.tvCockpitStatus)).getText().toString());
        when(controller.isControlUnitReadyForCommands()).thenReturn(true);
        when(controller.getControlUnitSystemMode()).thenReturn(2);
        Field callback = MainActivity.class.getDeclaredField("callback");
        callback.setAccessible(true);
        ((SmoovBleController.StatusCallback) callback.get(activity)).onWorkflowStatus("standby");
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller, never()).wakeControlUnit32();
        verify(controller, never()).stepSpeed32(anyInt(), anyBoolean());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void manualDisconnectSurvivesConfigurationChangeButNotFreshStart() throws Exception {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                .grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN,
                        android.Manifest.permission.BLUETOOTH_CONNECT);
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        SmoovKeyStore store = mock(SmoovKeyStore.class);
        when(controller.getKeyStore()).thenReturn(store);
        when(store.loadDeviceAddress()).thenReturn("02:00:00:00:00:01");
        when(store.loadKey(anyString())).thenReturn(new byte[16]);
        when(store.loadControlAddress(anyString())).thenReturn("02:00:00:00:00:02");
        when(controller.connect(anyString())).thenReturn(true);
        controllerField.set(activity, controller);
        Field manual = MainActivity.class.getDeclaredField("manualDisconnected");
        manual.setAccessible(true);
        manual.setBoolean(activity, true);
        assertEquals(Boolean.TRUE, activity.onRetainCustomNonConfigurationInstance());
        Method unlock = MainActivity.class.getDeclaredMethod("onPinUnlocked");
        unlock.setAccessible(true);
        unlock.invoke(activity);
        verify(controller, never()).connect(anyString());

        manual.setBoolean(activity, false);
        unlock.invoke(activity);
        verify(controller).connect("02:00:00:00:00:01");
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void disconnectedCockpitActionsReconnectThenWakeWithoutDriving() throws Exception {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                .grantPermissions(android.Manifest.permission.BLUETOOTH_SCAN,
                        android.Manifest.permission.BLUETOOTH_CONNECT);
        for (int action = 0; action < 3; action++) {
            ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
            MainActivity activity = lifecycle.get();
            if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
                activity.findViewById(R.id.wizardCancel).performClick();
            Field controllerField = MainActivity.class.getDeclaredField("controller");
            controllerField.setAccessible(true);
            SmoovBleController original = (SmoovBleController) controllerField.get(activity);
            SmoovBleController controller = mock(SmoovBleController.class);
            SmoovKeyStore store = mock(SmoovKeyStore.class);
            when(controller.getKeyStore()).thenReturn(store);
            when(store.loadDeviceAddress()).thenReturn("02:00:00:00:00:01");
            when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
            when(controller.connect(anyString())).thenReturn(true);
            when(controller.wakeControlUnit32()).thenReturn(true);
            controllerField.set(activity, controller);
            for (String name : new String[]{"manualDisconnected", "storedSetupReady", "pinUnlocked"}) {
                Field field = MainActivity.class.getDeclaredField(name);
                field.setAccessible(true);
                field.setBoolean(activity, true);
            }
            Method update = MainActivity.class.getDeclaredMethod("updateDriveControls");
            update.setAccessible(true);
            update.invoke(activity);
            if (action == 0) activity.findViewById(R.id.btnCockpitConnection).performClick();
            if (action == 1) {
                activity.findViewById(R.id.btnSpeedUp).performClick();
                verify(controller, never()).connect(anyString());
                activity.findViewById(R.id.btnSpeedUp).performClick();
            }
            if (action == 2) activity.findViewById(R.id.btnShortStop).performLongClick();
            verify(controller).connect("02:00:00:00:00:01");
            verify(controller, never()).stepSpeed32(anyInt(), anyBoolean());
            verify(controller, never()).stop32(anyBoolean());
            when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.CONNECTED);
            when(controller.isControlUnitReadyForCommands()).thenReturn(true);
            when(controller.getControlUnitSystemMode()).thenReturn(2);
            Field callback = MainActivity.class.getDeclaredField("callback");
            callback.setAccessible(true);
            SmoovBleController.StatusCallback status = (SmoovBleController.StatusCallback) callback.get(activity);
            status.onWorkflowStatus("standby");
            shadowOf(Looper.getMainLooper()).idle();
            verify(controller, times(1)).wakeControlUnit32();
            status.onWorkflowStatus("standby");
            shadowOf(Looper.getMainLooper()).idle();
            verify(controller, times(1)).wakeControlUnit32();
            when(controller.getControlUnitSystemMode()).thenReturn(1);
            status.onReadinessChanged(true);
            shadowOf(Looper.getMainLooper()).idle();
            verify(controller, never()).stepSpeed32(anyInt(), anyBoolean());
            verify(controller, never()).stop32(anyBoolean());
            controllerField.set(activity, original);
            lifecycle.destroy();
        }
    }

    @Test
    public void replacingControlPairingWarnsThatPreviousPairingMayStopWorking() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        shadowOf(Looper.getMainLooper()).idle();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.canScanControlUnitQrCode()).thenReturn(true);
        when(controller.hasControlUnitKey()).thenReturn(true);
        controllerField.set(activity, controller);
        Button pairing = activity.findViewById(R.id.btnPairControlUnit);
        pairing.setEnabled(true);
        pairing.performClick();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertTrue(((TextView) dialog.findViewById(android.R.id.message)).getText()
                .toString().contains("bisherige Kopplung"));
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void errorsAreVisibleInCockpitAndSettings() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field callbackField = MainActivity.class.getDeclaredField("callback");
        callbackField.setAccessible(true);
        SmoovBleController.StatusCallback callback =
                (SmoovBleController.StatusCallback) callbackField.get(activity);
        callback.onError("Testfehler");
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(((TextView) activity.findViewById(R.id.tvCockpitStatus)).getText()
                .toString().contains("Testfehler"));
        assertTrue(((TextView) activity.findViewById(R.id.tvWorkflow)).getText()
                .toString().contains("Testfehler"));
        lifecycle.destroy();
    }

    @Test
    public void activeEcoSettingsDialogUpdatesStepWithoutChangingSupport() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isControlUnitInStandby()).thenReturn(true);
        controllerField.set(activity, controller);
        Field profile = MainActivity.class.getDeclaredField("currentProfile");
        profile.setAccessible(true);
        profile.setInt(activity, 3);
        Field settings = MainActivity.class.getDeclaredField("currentDriveSettings");
        settings.setAccessible(true);
        settings.set(activity, new SmoovDriveSettings(new byte[]{40, 16, 0, 38, 22, 45, 16, 0, 50, 0, 50}));
        Method open = MainActivity.class.getDeclaredMethod("showActiveDriveSettingsDialog");
        open.setAccessible(true);
        open.invoke(activity);
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        EditText first = firstEditText(dialog.getWindow().getDecorView());
        assertTrue(first.getHint().toString().contains("Schrittweite"));
        first.setText("8");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        verify(controller).writeActiveDriveSettings(eq(3), org.mockito.ArgumentMatchers.isNull(),
                eq(8), org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void highCutoffRequiresConfirmationBeforeWriting() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        shadowOf(Looper.getMainLooper()).idle();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isControlUnitInStandby()).thenReturn(true);
        controllerField.set(activity, controller);
        Field profile = MainActivity.class.getDeclaredField("currentProfile");
        profile.setAccessible(true);
        profile.setInt(activity, 3);
        Field settings = MainActivity.class.getDeclaredField("currentDriveSettings");
        settings.setAccessible(true);
        settings.set(activity, new SmoovDriveSettings(new byte[]{40, 16, 0, 38, 22, 45, 16, 0, 50, 0, 50}));
        Method open = MainActivity.class.getDeclaredMethod("showActiveDriveSettingsDialog");
        open.setAccessible(true);
        open.invoke(activity);
        shadowOf(Looper.getMainLooper()).idle();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        EditText first = firstEditText(dialog.getWindow().getDecorView());
        EditText cutoff = (EditText) ((ViewGroup) first.getParent()).getChildAt(3);
        cutoff.setText("50");
        ((Spinner) ((ViewGroup) first.getParent()).getChildAt(4)).setSelection(1);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller, never()).writeActiveDriveSettings(anyInt(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(), eq(50),
                eq(SmoovDriveSettings.PerformanceMode.SOFT));
        AlertDialog warning = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotSame(dialog, warning);
        assertTrue(((TextView) warning.findViewById(android.R.id.message)).getText()
                .toString().contains("Kurvendynamik"));
        warning.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller).writeActiveDriveSettings(eq(3), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(), eq(50),
                eq(SmoovDriveSettings.PerformanceMode.SOFT));
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    @Config(qualifiers = "de-w320dp-h480dp-xhdpi")
    public void cockpitKeepsControlsVisibleOnSmallScreenWithLargeText() {
        android.content.res.Resources resources = org.robolectric.RuntimeEnvironment.getApplication().getResources();
        android.content.res.Configuration original = new android.content.res.Configuration(resources.getConfiguration());
        android.content.res.Configuration largeText = new android.content.res.Configuration(original);
        largeText.fontScale = 1.5f;
        resources.updateConfiguration(largeText, resources.getDisplayMetrics());
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        View cockpit = activity.findViewById(R.id.cockpit);
        float density = resources.getDisplayMetrics().density;
        int width = (int) (320 * density);
        int height = (int) (480 * density);
        cockpit.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        cockpit.layout(0, 0, width, height);
        ViewGroup circle = activity.findViewById(R.id.cockpitCircle);
        ViewGroup circleParent = (ViewGroup) circle.getParent();
        assertEquals(circle.getWidth(), circle.getHeight());
        assertTrue("circle clipped", circle.getTop() >= 0 && circle.getBottom() <= circleParent.getHeight());
        int previousBottom = 0;
        for (int id : new int[]{R.id.tvCockpitBattery, R.id.tvCockpitSpeed,
                R.id.tvCockpitProfile, R.id.btnShortStop}) {
            View child = activity.findViewById(id);
            assertTrue("circle child clipped: " + id, child.getTop() >= 0 && child.getBottom() <= circle.getHeight());
            assertTrue("circle children overlap: " + id, child.getTop() >= previousBottom);
            previousBottom = child.getBottom();
        }
        for (int id : new int[]{R.id.btnSpeedUp, R.id.btnSpeedDown, R.id.btnShortStop}) {
            assertTrue("touch target too small: " + id, activity.findViewById(id).getHeight() >= 48 * density);
        }
        lifecycle.destroy();
        resources.updateConfiguration(original, resources.getDisplayMetrics());
    }

    @Test
    public void speedUnitConvertsExistingValueAndSurvivesRestart() throws Exception {
        org.robolectric.RuntimeEnvironment.getApplication()
                .getSharedPreferences("display_settings", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit();
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field speed = MainActivity.class.getDeclaredField("lastDisplayedSpeed");
        speed.setAccessible(true);
        speed.set(activity, 10000);
        Method update = MainActivity.class.getDeclaredMethod("updateSpeedDisplay");
        update.setAccessible(true);
        update.invoke(activity);
        TextView display = activity.findViewById(R.id.tvCockpitSpeed);
        assertEquals(String.format(java.util.Locale.getDefault(), "%.1f km/h", 36.0),
                display.getText().toString());
        activity.findViewById(R.id.btnSpeedUnit).performClick();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        dialog.getListView().performItemClick(dialog.getListView().getChildAt(1), 1,
                dialog.getListView().getItemIdAtPosition(1));
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(String.format(java.util.Locale.getDefault(), "%.1f mph", 36.0 / 1.609344),
                display.getText().toString());
        lifecycle.destroy();

        ActivityController<MainActivity> restarted = Robolectric.buildActivity(MainActivity.class).setup();
        TextView restartedDisplay = restarted.get().findViewById(R.id.tvCockpitSpeed);
        assertEquals("-- mph", restartedDisplay.getText().toString());
        restarted.destroy();
        org.robolectric.RuntimeEnvironment.getApplication()
                .getSharedPreferences("display_settings", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit();
    }

    private EditText firstEditText(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = firstEditText(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test
    public void searchButtonWorksBeforeAnyConnectionAttempt() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        controllerField.set(activity, controller);
        Field unlocked = MainActivity.class.getDeclaredField("pinUnlocked");
        unlocked.setAccessible(true);
        unlocked.setBoolean(activity, true);
        Field foreground = MainActivity.class.getDeclaredField("foreground");
        foreground.setAccessible(true);
        foreground.setBoolean(activity, false);

        activity.findViewById(R.id.btnFindPowerUnit).performClick();
        Field target = MainActivity.class.getDeclaredField("discoveryTarget");
        target.setAccessible(true);
        assertEquals("POWER_UNIT", target.get(activity).toString());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void differentPowerUnitRequiresExplicitConfirmation() throws Exception {
        shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).grantPermissions(
                android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.BLUETOOTH_SCAN);
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        SmoovKeyStore store = mock(SmoovKeyStore.class);
        when(controller.getKeyStore()).thenReturn(store);
        when(store.loadDeviceAddress()).thenReturn("02:00:00:00:00:01");
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        controllerField.set(activity, controller);
        Field unlocked = MainActivity.class.getDeclaredField("pinUnlocked");
        unlocked.setAccessible(true);
        unlocked.setBoolean(activity, true);
        ((EditText) activity.findViewById(R.id.etDeviceMac)).setText("02:00:00:00:00:02");

        activity.findViewById(R.id.btnConnect).performClick();
        AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        verify(controller, never()).connect(anyString());
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller, never()).connect(anyString());
        activity.findViewById(R.id.btnConnect).performClick();
        confirm = (AlertDialog) ShadowDialog.getLatestDialog();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller).connect("02:00:00:00:00:02");
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void powerDiscoveryImmediatelyAsksAndRequiresSelectionWhenAnotherAppears() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.getKeyStore()).thenReturn(mock(SmoovKeyStore.class));
        controllerField.set(activity, controller);
        Field target = MainActivity.class.getDeclaredField("discoveryTarget");
        target.setAccessible(true);
        Class<?> targetType = target.getType();
        Object power = targetType.getEnumConstants()[0];
        Method add = MainActivity.class.getDeclaredMethod("addDiscoveredDevice", targetType, String.class, String.class);
        add.setAccessible(true);
        EditText address = activity.findViewById(R.id.etDeviceMac);
        address.setText("");

        target.set(activity, power);
        add.invoke(activity, power, "02:00:00:00:00:01", "smoov_test");
        AlertDialog several = (AlertDialog) ShadowDialog.getLatestDialog();
        assertEquals(1, several.getListView().getCount());
        assertTrue(several.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        assertEquals("", address.getText().toString());
        add.invoke(activity, power, "02:00:00:00:00:01", "smoov_test");
        assertEquals(1, several.getListView().getCount());
        add.invoke(activity, power, "02:00:00:00:00:02", "smoov_test2");
        assertEquals(2, several.getListView().getCount());
        assertTrue(!several.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        several.getListView().setItemChecked(1, true);
        several.getListView().performItemClick(
                several.getListView().getChildAt(1), 1, several.getListView().getItemIdAtPosition(1));
        assertTrue(several.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        several.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("02:00:00:00:00:02", address.getText().toString());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void selectingDiscoveredDriveStartsSetupConnectionAndOpensDriveQr() throws Exception {
        shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).grantPermissions(
                android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.BLUETOOTH_SCAN,
                android.Manifest.permission.CAMERA);
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.getKeyStore()).thenReturn(mock(SmoovKeyStore.class));
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        when(controller.connectPowerUnitForSetup(anyString())).thenReturn(true);
        controllerField.set(activity, controller);
        Field unlocked = MainActivity.class.getDeclaredField("pinUnlocked");
        unlocked.setAccessible(true);
        unlocked.setBoolean(activity, true);
        Field freshSetup = MainActivity.class.getDeclaredField("freshSetup");
        freshSetup.setAccessible(true);
        freshSetup.setBoolean(activity, true);
        Field foreground = MainActivity.class.getDeclaredField("foreground");
        foreground.setAccessible(true);
        foreground.setBoolean(activity, true);
        Field step = MainActivity.class.getDeclaredField("setupStep");
        step.setAccessible(true);
        step.set(activity, java.util.Arrays.stream(step.getType().getEnumConstants())
                .filter(value -> value.toString().equals("SEARCH_POWER")).findFirst().get());
        Field launcherField = MainActivity.class.getDeclaredField("qrScanLauncher");
        launcherField.setAccessible(true);
        @SuppressWarnings("unchecked")
        androidx.activity.result.ActivityResultLauncher<com.journeyapps.barcodescanner.ScanOptions> launcher =
                mock(androidx.activity.result.ActivityResultLauncher.class);
        launcherField.set(activity, launcher);
        Field target = MainActivity.class.getDeclaredField("discoveryTarget");
        target.setAccessible(true);
        Object power = target.getType().getEnumConstants()[0];
        target.set(activity, power);
        Method add = MainActivity.class.getDeclaredMethod("addDiscoveredDevice",
                target.getType(), String.class, String.class);
        add.setAccessible(true);
        String address = "02:00:00:00:00:01";
        add.invoke(activity, power, address, "smoov_test");
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller).connectPowerUnitForSetup(address);
        assertEquals("WAIT_POWER", step.get(activity).toString());

        when(controller.canScanPowerUnitQrCode()).thenReturn(true);
        Field callback = MainActivity.class.getDeclaredField("callback");
        callback.setAccessible(true);
        ((SmoovBleController.StatusCallback) callback.get(activity)).onWorkflowStatus("GATT bereit");
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("POWER_QR", step.get(activity).toString());
        verify(launcher).launch(org.mockito.ArgumentMatchers.any(com.journeyapps.barcodescanner.ScanOptions.class));
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void powerConnectionErrorIsVisibleInSetupWizard() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field step = MainActivity.class.getDeclaredField("setupStep");
        step.setAccessible(true);
        step.set(activity, java.util.Arrays.stream(step.getType().getEnumConstants())
                .filter(value -> value.toString().equals("WAIT_POWER")).findFirst().get());
        Field callback = MainActivity.class.getDeclaredField("callback");
        callback.setAccessible(true);
        ((SmoovBleController.StatusCallback) callback.get(activity)).onError("Bluetooth-Status 133");
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(((TextView) activity.findViewById(R.id.wizardMessage))
                .getText().toString().contains("Bluetooth-Status 133"));
        assertEquals("SEARCH_POWER", step.get(activity).toString());
        lifecycle.destroy();
    }

    @Test
    public void discoverySeparatesPowerAndControlAdvertisements() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field target = MainActivity.class.getDeclaredField("discoveryTarget");
        target.setAccessible(true);
        Object[] types = target.getType().getEnumConstants();
        Method match = MainActivity.class.getDeclaredMethod("matchesDiscoveryName", target.getType(), String.class);
        match.setAccessible(true);
        assertTrue((Boolean) match.invoke(activity, types[0], "smoov_test"));
        assertTrue(!(Boolean) match.invoke(activity, types[0], "O10CU_test"));
        assertTrue((Boolean) match.invoke(activity, types[1], "O10CU_test"));
        assertTrue(!(Boolean) match.invoke(activity, types[1], "smoov_test"));
        lifecycle.destroy();
    }

    @Test
    public void unlockingIncompleteSetupRequestsPowerUnitDiscovery() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        SmoovKeyStore store = mock(SmoovKeyStore.class);
        when(controller.getKeyStore()).thenReturn(store);
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        when(store.loadDeviceAddress()).thenReturn("02:00:00:00:00:01");
        when(store.loadKey("PU:02:00:00:00:00:01")).thenReturn(new byte[16]);
        controllerField.set(activity, controller);
        Field unlocked = MainActivity.class.getDeclaredField("pinUnlocked");
        unlocked.setAccessible(true);
        unlocked.setBoolean(activity, true);
        Field foreground = MainActivity.class.getDeclaredField("foreground");
        foreground.setAccessible(true);
        foreground.setBoolean(activity, false);

        Method unlock = MainActivity.class.getDeclaredMethod("onPinUnlocked");
        unlock.setAccessible(true);
        unlock.invoke(activity);
        Field target = MainActivity.class.getDeclaredField("discoveryTarget");
        target.setAccessible(true);
        assertEquals("POWER_UNIT", target.get(activity).toString());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.setupWizard).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.cockpit).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.mainScroll).getVisibility());
        assertTrue(activity.findViewById(R.id.setupWizard).isClickable());
        verify(controller, never()).connect(org.mockito.ArgumentMatchers.anyString());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void setupOffersControlQrOnlyAfterConfirmedPowerConnection() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        controllerField.set(activity, controller);
        Field step = MainActivity.class.getDeclaredField("setupStep");
        step.setAccessible(true);
        Object wait = java.util.Arrays.stream(step.getType().getEnumConstants())
                .filter(value -> value.toString().equals("WAIT_AES")).findFirst().get();
        step.set(activity, wait);
        Method update = MainActivity.class.getDeclaredMethod("updateSetupWizard");
        update.setAccessible(true);
        update.invoke(activity);
        assertEquals("WAIT_AES", step.get(activity).toString());
        verify(controller, never()).pairControlUnitQrCode(anyString());

        when(controller.canScanControlUnitQrCode()).thenReturn(true);
        update.invoke(activity);
        assertEquals("CONTROL_QR", step.get(activity).toString());
        assertEquals(activity.getString(R.string.scan_control_qr),
                ((Button) activity.findViewById(R.id.wizardAction)).getText().toString());
        update.invoke(activity);
        verify(controller, never()).pairControlUnitQrCode(anyString());

        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void duplicateControlQrOffersRescanOrSetupRestart() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        controllerField.set(activity, controller);
        String code = "AAAAAAAAAAAAAAAAAAAAAA";
        when(controller.isSamePowerUnitQrCode(code)).thenReturn(true);
        when(controller.canScanControlUnitQrCode()).thenReturn(true);
        Field step = MainActivity.class.getDeclaredField("setupStep");
        step.setAccessible(true);
        step.set(activity, java.util.Arrays.stream(step.getType().getEnumConstants())
                .filter(value -> value.toString().equals("CONTROL_QR")).findFirst().get());
        Field launcherField = MainActivity.class.getDeclaredField("qrScanLauncher");
        launcherField.setAccessible(true);
        @SuppressWarnings("unchecked")
        androidx.activity.result.ActivityResultLauncher<com.journeyapps.barcodescanner.ScanOptions> launcher =
                mock(androidx.activity.result.ActivityResultLauncher.class);
        launcherField.set(activity, launcher);
        shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                .grantPermissions(android.Manifest.permission.CAMERA);
        activity.findViewById(R.id.btnPairControlUnit).setEnabled(true);
        Method handle = MainActivity.class.getDeclaredMethod("handleControlQrCode", String.class);
        handle.setAccessible(true);

        handle.invoke(activity, "~~~~~~~~~~~~~~~~~~~~~~");
        verify(controller, never()).pairControlUnitQrCode(anyString());
        assertEquals(activity.getString(R.string.control_qr_invalid),
                ((TextView) activity.findViewById(R.id.wizardMessage)).getText().toString());
        handle.invoke(activity, code);
        verify(controller).isSamePowerUnitQrCode(code);
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertTrue(((TextView) dialog.findViewById(android.R.id.message)).getText().toString()
                .contains(activity.getString(R.string.duplicate_qr_message)));
        activity.findViewById(R.id.btnPairControlUnit).setEnabled(true);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller, atLeast(1)).canScanControlUnitQrCode();
        verify(launcher).launch(org.mockito.ArgumentMatchers.any(com.journeyapps.barcodescanner.ScanOptions.class));
        verify(controller, never()).pairControlUnitQrCode(anyString());

        handle.invoke(activity, code);
        dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller).disconnect();
        assertEquals("SEARCH_POWER", step.get(activity).toString());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void setupQueuesQrLaunchUntilActivityIsForeground() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        controllerField.set(activity, controller);
        Field foreground = MainActivity.class.getDeclaredField("foreground");
        foreground.setAccessible(true);
        foreground.setBoolean(activity, false);
        Field step = MainActivity.class.getDeclaredField("setupStep");
        step.setAccessible(true);
        Object wait = java.util.Arrays.stream(step.getType().getEnumConstants())
                .filter(value -> value.toString().equals("WAIT_POWER")).findFirst().get();
        step.set(activity, wait);
        when(controller.canScanPowerUnitQrCode()).thenReturn(true);
        Method update = MainActivity.class.getDeclaredMethod("updateSetupWizard");
        update.setAccessible(true);
        update.invoke(activity);
        Field pending = MainActivity.class.getDeclaredField("automaticQrPending");
        pending.setAccessible(true);
        assertTrue(pending.getBoolean(activity));
        assertEquals("POWER_QR", step.get(activity).toString());
        when(controller.canScanPowerUnitQrCode()).thenReturn(false);
        when(controller.canScanControlUnitQrCode()).thenReturn(false);
        update.invoke(activity);
        assertTrue(pending.getBoolean(activity));

        shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                .grantPermissions(android.Manifest.permission.CAMERA);
        Field launcherField = MainActivity.class.getDeclaredField("qrScanLauncher");
        launcherField.setAccessible(true);
        @SuppressWarnings("unchecked")
        androidx.activity.result.ActivityResultLauncher<com.journeyapps.barcodescanner.ScanOptions> launcher =
                mock(androidx.activity.result.ActivityResultLauncher.class);
        launcherField.set(activity, launcher);
        when(controller.canScanPowerUnitQrCode()).thenReturn(true);
        foreground.setBoolean(activity, true);
        Method start = MainActivity.class.getDeclaredMethod("startPendingSetupQr");
        start.setAccessible(true);
        start.invoke(activity);
        start.invoke(activity);
        verify(launcher, times(1)).launch(
                org.mockito.ArgumentMatchers.any(com.journeyapps.barcodescanner.ScanOptions.class));
        clearInvocations(launcher);
        Field qrTarget = MainActivity.class.getDeclaredField("qrTarget");
        qrTarget.setAccessible(true);
        qrTarget.set(activity, null);
        Object waitAes = java.util.Arrays.stream(step.getType().getEnumConstants())
                .filter(value -> value.toString().equals("WAIT_AES")).findFirst().get();
        step.set(activity, waitAes);
        foreground.setBoolean(activity, false);
        when(controller.canScanControlUnitQrCode()).thenReturn(true);
        update.invoke(activity);
        assertEquals("CONTROL_QR", step.get(activity).toString());
        foreground.setBoolean(activity, true);
        start.invoke(activity);
        start.invoke(activity);
        assertEquals(null, qrTarget.get(activity));
        verify(launcher, never()).launch(
                org.mockito.ArgumentMatchers.any(com.journeyapps.barcodescanner.ScanOptions.class));
        assertEquals(activity.getString(R.string.wizard_control_qr_help),
                ((TextView) activity.findViewById(R.id.wizardMessage)).getText().toString());
        activity.findViewById(R.id.wizardAction).performClick();
        assertEquals("CONTROL_UNIT", qrTarget.get(activity).toString());
        verify(launcher, times(1)).launch(
                org.mockito.ArgumentMatchers.any(com.journeyapps.barcodescanner.ScanOptions.class));
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void setupCancellationStopsAutomaticConnectionAndAllowsRestart() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.getConnectionState()).thenReturn(SmoovBleController.ConnectionState.DISCONNECTED);
        controllerField.set(activity, controller);
        for (String name : new String[] {"pinUnlocked", "autoConnectRequested", "autoControlRequested"}) {
            Field flag = MainActivity.class.getDeclaredField(name);
            flag.setAccessible(true);
            flag.setBoolean(activity, true);
        }
        Field foreground = MainActivity.class.getDeclaredField("foreground");
        foreground.setAccessible(true);
        foreground.setBoolean(activity, false);
        Method start = MainActivity.class.getDeclaredMethod("startSetupWizard");
        start.setAccessible(true);
        start.invoke(activity);
        activity.findViewById(R.id.wizardCancel).performClick();
        assertEquals(View.GONE, activity.findViewById(R.id.setupWizard).getVisibility());
        Field automatic = MainActivity.class.getDeclaredField("autoConnectRequested");
        automatic.setAccessible(true);
        assertTrue(!automatic.getBoolean(activity));
        start.invoke(activity);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.setupWizard).getVisibility());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void setupSocTimeoutOffersRetryInsteadOfControlQr() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field step = MainActivity.class.getDeclaredField("setupStep");
        step.setAccessible(true);
        Object wait = java.util.Arrays.stream(step.getType().getEnumConstants())
                .filter(value -> value.toString().equals("WAIT_AES")).findFirst().get();
        step.set(activity, wait);
        Field callbackField = MainActivity.class.getDeclaredField("callback");
        callbackField.setAccessible(true);
        ((SmoovBleController.StatusCallback) callbackField.get(activity)).onSocReadFailed("Zeitlimit");
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("SEARCH_POWER", step.get(activity).toString());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.wizardAction).getVisibility());
        assertTrue(((TextView) activity.findViewById(R.id.wizardMessage)).getText().toString().contains("Zeitlimit"));
        lifecycle.destroy();
    }

    @Test
    public void setupCompletesOnlyWhenControlSessionIsReady() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        controllerField.set(activity, controller);
        Field step = MainActivity.class.getDeclaredField("setupStep");
        step.setAccessible(true);
        Object wait = java.util.Arrays.stream(step.getType().getEnumConstants())
                .filter(value -> value.toString().equals("WAIT_KEY")).findFirst().get();
        step.set(activity, wait);
        Method update = MainActivity.class.getDeclaredMethod("updateSetupWizard");
        update.setAccessible(true);
        when(controller.canSwitchToControlEndpoint()).thenReturn(true);
        update.invoke(activity);
        assertEquals("SEARCH_CONTROL", step.get(activity).toString());
        update.invoke(activity);
        assertEquals("SEARCH_CONTROL", step.get(activity).toString());
        when(controller.isControlUnitReadyForCommands()).thenReturn(true);
        update.invoke(activity);
        assertEquals(null, step.get(activity));
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cockpit).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.setupWizard).getVisibility());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void controlDiscoveryAutomaticallyUsesSingleDeviceButNotAmbiguousResults() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.setControlEndpointAddress(anyString())).thenReturn(true);
        when(controller.canSwitchToControlEndpoint()).thenReturn(true);
        when(controller.hasControlEndpointAddress()).thenReturn(true);
        when(controller.startControlEndpointSession()).thenReturn(true);
        controllerField.set(activity, controller);
        for (String name : new String[] {"foreground", "pinUnlocked", "autoControlRequested"}) {
            Field flag = MainActivity.class.getDeclaredField(name);
            flag.setAccessible(true);
            flag.setBoolean(activity, true);
        }
        Field target = MainActivity.class.getDeclaredField("discoveryTarget");
        target.setAccessible(true);
        Object control = java.util.Arrays.stream(target.getType().getEnumConstants())
                .filter(value -> value.toString().equals("CONTROL_UNIT")).findFirst().get();
        Method add = MainActivity.class.getDeclaredMethod("addDiscoveredDevice", target.getType(), String.class, String.class);
        add.setAccessible(true);
        Method finish = MainActivity.class.getDeclaredMethod("finishDiscovery");
        finish.setAccessible(true);
        target.set(activity, control);
        add.invoke(activity, control, "02:00:00:00:00:01", "O10CU_first");
        verify(controller, never()).setControlEndpointAddress(anyString());
        finish.invoke(activity);
        verify(controller).setControlEndpointAddress("02:00:00:00:00:01");
        verify(controller).startControlEndpointSession();
        clearInvocations(controller);
        Field devices = MainActivity.class.getDeclaredField("foundDevices");
        devices.setAccessible(true);
        ((Map<?, ?>) devices.get(activity)).clear();
        target.set(activity, control);
        add.invoke(activity, control, "02:00:00:00:00:01", "O10CU_first");
        add.invoke(activity, control, "02:00:00:00:00:02", "O10CU_second");
        finish.invoke(activity);
        verify(controller, never()).setControlEndpointAddress(anyString());
        verify(controller, never()).startControlEndpointSession();
        AlertDialog choices = (AlertDialog) ShadowDialog.getLatestDialog();
        assertEquals(2, choices.getListView().getCount());
        assertTrue(!choices.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        choices.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void probeTimeoutRestoresSavedKeyOnceBeforeRetryingControlSession() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        controllerField.set(activity, controller);
        for (String name : new String[] {"foreground", "pinUnlocked", "autoConnectRequested",
                "autoControlRequested", "storedSetupReady"}) {
            Field flag = MainActivity.class.getDeclaredField(name);
            flag.setAccessible(true);
            flag.setBoolean(activity, true);
        }
        Field callbackField = MainActivity.class.getDeclaredField("callback");
        callbackField.setAccessible(true);
        SmoovBleController.StatusCallback callback =
                (SmoovBleController.StatusCallback) callbackField.get(activity);
        callback.onControlProbeResponseTimeout();
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller).disconnect();
        when(controller.isAesCommunicationReady()).thenReturn(true);
        when(controller.restoreStoredControlUnitKey()).thenReturn(true);
        Method start = MainActivity.class.getDeclaredMethod("startAutomaticControlIfReady");
        start.setAccessible(true);
        start.invoke(activity);
        start.invoke(activity);
        verify(controller, times(1)).restoreStoredControlUnitKey();
        verify(controller, never()).startControlEndpointSession();
        when(controller.canSwitchToControlEndpoint()).thenReturn(true);
        when(controller.hasControlEndpointAddress()).thenReturn(true);
        when(controller.startControlEndpointSession()).thenReturn(true);
        callback.onStoredControlKeyRestored(true);
        shadowOf(Looper.getMainLooper()).idle();
        verify(controller).startControlEndpointSession();
        callback.onControlProbeResponseTimeout();
        shadowOf(Looper.getMainLooper()).idle();
        Field auto = MainActivity.class.getDeclaredField("autoControlRequested");
        auto.setAccessible(true);
        assertTrue(!auto.getBoolean(activity));
        verify(controller, times(1)).restoreStoredControlUnitKey();
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void rejectedStoredKeyStopsRecoveryWithoutStartingControlSession() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        controllerField.set(activity, controller);
        for (String name : new String[] {"restoreControlKey", "restoreControlKeyStarted",
                "autoConnectRequested", "autoControlRequested"}) {
            Field flag = MainActivity.class.getDeclaredField(name);
            flag.setAccessible(true);
            flag.setBoolean(activity, true);
        }
        Field callbackField = MainActivity.class.getDeclaredField("callback");
        callbackField.setAccessible(true);
        ((SmoovBleController.StatusCallback) callbackField.get(activity)).onStoredControlKeyRestored(false);
        shadowOf(Looper.getMainLooper()).idle();
        Field auto = MainActivity.class.getDeclaredField("autoControlRequested");
        auto.setAccessible(true);
        assertTrue(!auto.getBoolean(activity));
        verify(controller, never()).startControlEndpointSession();
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void existingCompleteSetupReconnectsWithoutWizard() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        SmoovKeyStore store = mock(SmoovKeyStore.class);
        when(controller.getKeyStore()).thenReturn(store);
        when(store.loadDeviceAddress()).thenReturn("02:00:00:00:00:01");
        when(store.loadKey(anyString())).thenReturn(new byte[16]);
        when(store.loadControlAddress(anyString())).thenReturn("02:00:00:00:00:02");
        controllerField.set(activity, controller);
        Field foreground = MainActivity.class.getDeclaredField("foreground");
        foreground.setAccessible(true);
        foreground.setBoolean(activity, false);
        Method unlock = MainActivity.class.getDeclaredMethod("onPinUnlocked");
        unlock.setAccessible(true);
        unlock.invoke(activity);
        assertEquals(View.GONE, activity.findViewById(R.id.setupWizard).getVisibility());
        Field auto = MainActivity.class.getDeclaredField("autoConnectRequested");
        auto.setAccessible(true);
        assertTrue(auto.getBoolean(activity));
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void automaticControlConnectionWaitsForDeviceSelection() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.canSwitchToControlEndpoint()).thenReturn(true);
        when(controller.hasControlEndpointAddress()).thenReturn(true);
        controllerField.set(activity, controller);
        for (String name : new String[] {"foreground", "pinUnlocked", "autoControlRequested", "discoverySelectionPending"}) {
            Field flag = MainActivity.class.getDeclaredField(name);
            flag.setAccessible(true);
            flag.setBoolean(activity, true);
        }
        Method start = MainActivity.class.getDeclaredMethod("startAutomaticControlIfReady");
        start.setAccessible(true);
        start.invoke(activity);
        verify(controller, never()).startControlEndpointSession();
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void diagnosticUpdatesDoNotMoveEitherScrollView() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE)
            activity.findViewById(R.id.wizardCancel).performClick();
        ((BottomNavigationView) activity.findViewById(R.id.bottomNavigation))
                .setSelectedItemId(R.id.navConnection);
        Method addDiagnostic = MainActivity.class.getDeclaredMethod("addDiagnostic", String.class);
        addDiagnostic.setAccessible(true);
        for (int i = 0; i < 50; i++) {
            addDiagnostic.invoke(activity, "Testereignis " + i);
        }
        ScrollView outer = activity.findViewById(R.id.mainScroll);
        ScrollView inner = activity.findViewById(R.id.diagnosticScroll);
        outer.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        outer.layout(0, 0, 360, 640);
        shadowOf(Looper.getMainLooper()).idle();
        outer.scrollTo(0, 120);
        inner.scrollTo(0, 0);
        int outerBefore = outer.getScrollY();

        addDiagnostic.invoke(activity, "Neues Ereignis");
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(outerBefore, outer.getScrollY());
        assertEquals(0, inner.getScrollY());
        TextView log = activity.findViewById(R.id.tvDiagnostics);
        assertTrue(log.getText().toString().contains("Neues Ereignis"));
        activity.findViewById(R.id.btnToggleDiagnostics).performClick();
        outer.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
        outer.layout(0, 0, 360, 640);
        shadowOf(Looper.getMainLooper()).idle();
        outer.scrollTo(0, outerBefore);
        activity.findViewById(R.id.btnLatestDiagnostics).performClick();
        assertTrue(inner.getScrollY() > 0);
        assertEquals(outerBefore, outer.getScrollY());
        lifecycle.destroy();
    }

    @Test
    public void speedButtonsSupportTapsHoldAndReleaseInBothDirections() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE) {
            activity.findViewById(R.id.wizardCancel).performClick();
        }
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isControlUnitReadyForCommands()).thenReturn(true);
        when(controller.getControlUnitSystemMode()).thenReturn(1);
        when(controller.stepSpeed32(anyInt(), anyBoolean())).thenReturn(true);
        when(controller.stepSpeed32(anyInt(), anyBoolean(), eq(true))).thenReturn(true);
        controllerField.set(activity, controller);
        Field enabled = MainActivity.class.getDeclaredField("remoteEnabled");
        enabled.setAccessible(true);
        enabled.setBoolean(activity, true);
        Method update = MainActivity.class.getDeclaredMethod("updateDriveControls");
        update.setAccessible(true);
        update.invoke(activity);

        for (int direction : new int[] {1, -1}) {
            Button button = activity.findViewById(direction == 1 ? R.id.btnSpeedUp : R.id.btnSpeedDown);
            for (int i = 0; i < 2; i++) {
                long tapTime = android.os.SystemClock.uptimeMillis();
                MotionEvent tapDown = MotionEvent.obtain(tapTime, tapTime, MotionEvent.ACTION_DOWN, 1, 1, 0);
                button.dispatchTouchEvent(tapDown);
                tapDown.recycle();
                MotionEvent tapUp = MotionEvent.obtain(tapTime, tapTime + 10, MotionEvent.ACTION_UP, 1, 1, 0);
                button.dispatchTouchEvent(tapUp);
                tapUp.recycle();
            }
            verify(controller, times(2)).stepSpeed32(direction, false);

            long now = android.os.SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 1, 1, 0);
            button.dispatchTouchEvent(down);
            down.recycle();
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(825));
            MotionEvent up = MotionEvent.obtain(now, now + 825, MotionEvent.ACTION_UP, 1, 1, 0);
            button.dispatchTouchEvent(up);
            up.recycle();
            verify(controller, atLeast(2)).stepSpeed32(direction, false, true);
            clearInvocations(controller);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(525));
            verify(controller, never()).stepSpeed32(direction, false, true);
            clearInvocations(controller);
        }
        Button button = activity.findViewById(R.id.btnSpeedUp);
        long now = android.os.SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 1, 1, 0);
        button.dispatchTouchEvent(down);
        down.recycle();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(525));
        verify(controller, times(1)).stepSpeed32(1, false, true);
        activity.onWindowFocusChanged(false);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        verify(controller, times(1)).stepSpeed32(1, false, true);
        clearInvocations(controller);
        now = android.os.SystemClock.uptimeMillis();
        down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 1, 1, 0);
        button.dispatchTouchEvent(down);
        down.recycle();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(525));
        verify(controller, times(1)).stepSpeed32(1, false, true);
        ((BottomNavigationView) activity.findViewById(R.id.bottomNavigation))
                .setSelectedItemId(R.id.navSettings);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        verify(controller, times(1)).stepSpeed32(1, false, true);
        verify(controller, atLeast(1)).cancelQueuedSpeedSteps(true);
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void standbyRequiresTwoPlusTapsAndLongStopWakesWithoutStopping() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isControlUnitReadyForCommands()).thenReturn(true);
        when(controller.getControlUnitSystemMode()).thenReturn(2);
        when(controller.isControlUnitInStandby()).thenReturn(true);
        controllerField.set(activity, controller);
        Field enabled = MainActivity.class.getDeclaredField("remoteEnabled");
        enabled.setAccessible(true);
        enabled.setBoolean(activity, true);
        Method update = MainActivity.class.getDeclaredMethod("updateDriveControls");
        update.setAccessible(true);
        update.invoke(activity);

        Button plus = activity.findViewById(R.id.btnSpeedUp);
        assertTrue(!activity.findViewById(R.id.btnSpeedDown).isEnabled());
        plus.performClick();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3));
        plus.performClick();
        verify(controller, never()).wakeControlUnit32();
        plus.performClick();
        verify(controller, times(1)).wakeControlUnit32();
        verify(controller, never()).stepSpeed32(anyInt(), anyBoolean());
        Button stop = activity.findViewById(R.id.btnShortStop);
        stop.performLongClick();
        verify(controller, times(2)).wakeControlUnit32();
        verify(controller, never()).stop32(anyBoolean());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void cockpitNavigationPreservesDiagnostics() {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        if (activity.findViewById(R.id.setupWizard).getVisibility() == View.VISIBLE) {
            activity.findViewById(R.id.wizardCancel).performClick();
        }
        BottomNavigationView navigation = activity.findViewById(R.id.bottomNavigation);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cockpit).getVisibility());
        navigation.setSelectedItemId(R.id.navSettings);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.mainScroll).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.cockpit).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.settingsGroup).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.connectionGroup).getVisibility());
        navigation.setSelectedItemId(R.id.navConnection);
        assertEquals(View.GONE, activity.findViewById(R.id.settingsGroup).getVisibility());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.connectionGroup).getVisibility());
        navigation.setSelectedItemId(R.id.navControl);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.cockpit).getVisibility());
        lifecycle.destroy();
    }

    @Test
    public void setupBlocksBottomNavigation() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Method show = MainActivity.class.getDeclaredMethod("startSetupWizard");
        show.setAccessible(true);
        show.invoke(activity);
        BottomNavigationView navigation = activity.findViewById(R.id.bottomNavigation);
        navigation.setSelectedItemId(R.id.navSettings);
        assertEquals(R.id.navControl, navigation.getSelectedItemId());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.setupWizard).getVisibility());
        assertEquals(View.GONE, activity.findViewById(R.id.mainScroll).getVisibility());
        lifecycle.destroy();
    }

    @Test
    public void controlDiscoveryOutsideSetupOpensConnectionTab() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        activity.findViewById(R.id.wizardCancel).performClick();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.canSwitchToControlEndpoint()).thenReturn(true);
        controllerField.set(activity, controller);
        Field foreground = MainActivity.class.getDeclaredField("foreground");
        foreground.setAccessible(true);
        foreground.setBoolean(activity, false);
        Field target = MainActivity.class.getDeclaredField("discoveryTarget");
        target.setAccessible(true);
        Object control = target.getType().getEnumConstants()[1];
        Method search = MainActivity.class.getDeclaredMethod("requestDiscovery", target.getType());
        search.setAccessible(true);
        search.invoke(activity, control);
        assertEquals(R.id.navConnection,
                ((BottomNavigationView) activity.findViewById(R.id.bottomNavigation)).getSelectedItemId());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.connectionGroup).getVisibility());
        controllerField.set(activity, original);
        lifecycle.destroy();
    }

    @Test
    public void longStopTouchDoesNotAlsoTriggerShortStop() throws Exception {
        ActivityController<MainActivity> lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = lifecycle.get();
        Field controllerField = MainActivity.class.getDeclaredField("controller");
        controllerField.setAccessible(true);
        SmoovBleController original = (SmoovBleController) controllerField.get(activity);
        SmoovBleController controller = mock(SmoovBleController.class);
        when(controller.isControlUnitReadyForCommands()).thenReturn(true);
        when(controller.getControlUnitSystemMode()).thenReturn(1);
        controllerField.set(activity, controller);
        Field enabled = MainActivity.class.getDeclaredField("remoteEnabled");
        enabled.setAccessible(true);
        enabled.setBoolean(activity, true);
        Method update = MainActivity.class.getDeclaredMethod("updateDriveControls");
        update.setAccessible(true);
        update.invoke(activity);
        Button stop = activity.findViewById(R.id.btnShortStop);
        stop.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY));
        stop.layout(0, 0, 200, 100);
        long now = android.os.SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 30, 30, 0);
        stop.dispatchTouchEvent(down);
        down.recycle();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800));
        MotionEvent up = MotionEvent.obtain(now, now + 800, MotionEvent.ACTION_UP, 30, 30, 0);
        stop.dispatchTouchEvent(up);
        up.recycle();
        verify(controller).stop32(true);
        verify(controller, never()).stop32(false);
        controllerField.set(activity, original);
        lifecycle.destroy();
    }
}
