package com.wheelchairdrivecontroller;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import android.os.SystemClock;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;

import com.wheelchairdrivecontroller.ble.SmoovBleController;
import com.wheelchairdrivecontroller.ble.SmoovSignalMonitor;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;

@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 32)
@LooperMode(LooperMode.Mode.PAUSED)
public class SmoovSignalServiceTest {
    private SmoovSignalService service;
    private SmoovBleController ble;
    private SmoovSignalMonitor monitor;

    @Before
    public void setUp() throws Exception {
        service = Robolectric.buildService(SmoovSignalService.class).create().get();
        ble = mock(SmoovBleController.class);
        monitor = new SmoovSignalMonitor(-95, -85, -75);
        set("ble", ble);
        set("monitor", monitor);
        set("recovery", -75);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20));
    }

    @After
    public void tearDown() throws Exception {
        staticSet("rssi", null);
        staticSet("rssiAt", -1L);
        service.onDestroy();
    }

    @Test
    public void unconfirmedStandbyRequiresFreshMeasurementsBeforeProbeAndSession() throws Exception {
        when(ble.stop32(true)).thenReturn(true);
        invoke("requestStandby");
        verify(ble).setSignalSpeedBlocked(true);
        verify(ble).stop32(true);

        stableSignal();
        invoke("advanceRecovery", SystemClock.elapsedRealtime() + 16_000);
        verify(ble).disconnect();
        verify(ble, never()).wakeControlUnit32();

        when(ble.canStartControlEndpointProbe()).thenReturn(true);
        when(ble.startControlEndpointProbe()).thenReturn(true);
        invoke("advanceRecovery", SystemClock.elapsedRealtime());
        verify(ble, never()).startControlEndpointProbe();
        stableSignal();
        invoke("advanceRecovery", SystemClock.elapsedRealtime());
        verify(ble).startControlEndpointProbe();
        verify(ble, never()).releaseSignalSession();

        when(ble.isSignalSessionPending()).thenReturn(true);
        when(ble.releaseSignalSession()).thenReturn(true);
        invoke("advanceRecovery", SystemClock.elapsedRealtime());
        verify(ble, never()).releaseSignalSession();
        stableSignal();
        invoke("advanceRecovery", SystemClock.elapsedRealtime());
        verify(ble).releaseSignalSession();
        verify(ble, never()).wakeControlUnit32();
    }

    @Test
    public void confirmedStandbyWakesOnlyAfterThreeGoodMeasurements() throws Exception {
        when(ble.stop32(true)).thenReturn(true);
        when(ble.isControlUnitInStandby()).thenReturn(true);
        when(ble.wakeControlUnit32()).thenReturn(true);
        invoke("requestStandby");
        sample();
        sample();
        invoke("advanceRecovery", SystemClock.elapsedRealtime());
        verify(ble, never()).wakeControlUnit32();
        sample();
        invoke("advanceRecovery", SystemClock.elapsedRealtime());
        verify(ble, times(1)).wakeControlUnit32();
    }

    @Test
    public void missingRssiResponseDisconnectsWithoutWaking() throws Exception {
        stableSignal();
        invoke("handleSignalTimeout");
        verify(ble).setSignalSpeedBlocked(true);
        verify(ble).disconnect();
        invoke("advanceRecovery", SystemClock.elapsedRealtime());
        verify(ble, never()).wakeControlUnit32();
        verify(ble, never()).releaseSignalSession();
        verify(ble, never()).startControlEndpointProbe();
    }

    @Test
    public void activeServicePublishesMeasurementsAndClearsFailedSamples() throws Exception {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                android.Manifest.permission.BLUETOOTH_CONNECT);
        BluetoothManager manager = (BluetoothManager) service.getSystemService(android.content.Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager.getAdapter();
        shadowOf(adapter).setEnabled(true);
        when(ble.isControlEndpointConnected()).thenReturn(true);
        staticSet("active", true);
        staticSet("current", service);
        Field tick = SmoovSignalService.class.getDeclaredField("tick");
        tick.setAccessible(true);
        try {
            ((Runnable) tick.get(service)).run();
            ArgumentCaptor<SmoovBleController.SignalCallback> callback =
                    ArgumentCaptor.forClass(SmoovBleController.SignalCallback.class);
            verify(ble).readControlSignal(callback.capture());
            callback.getValue().onSignal(-73);
            assertEquals(Integer.valueOf(-73), SmoovSignalService.Companion.getRssi());
            assertTrue(SmoovSignalService.Companion.isFresh());
            callback.getValue().onSignalUnavailable("test failure");
            assertFalse(SmoovSignalService.Companion.isFresh());
            verify(ble, never()).stop32(true);
        } finally {
            staticSet("active", false);
            staticSet("current", null);
        }
    }

    @Test
    public void oldActivityCannotDetachReplacement() throws Exception {
        Object oldOwner = new Object();
        Object newOwner = new Object();
        SmoovSignalService.Companion.attachActivity(oldOwner);
        SmoovSignalService.Companion.attachActivity(newOwner);
        SmoovSignalService.Companion.detachActivity(oldOwner);
        Field field = SmoovSignalService.class.getDeclaredField("activityOwner");
        field.setAccessible(true);
        java.lang.ref.WeakReference<?> owner = (java.lang.ref.WeakReference<?>) field.get(null);
        assertTrue(owner.get() == newOwner);
        SmoovSignalService.Companion.detachActivity(newOwner);
        assertFalse(field.get(null) != null);
    }

    @Test
    public void unexpectedServiceDestructionDisconnectsEvenWithActivityAttached() throws Exception {
        Object owner = new Object();
        SmoovSignalService.Companion.attachActivity(owner);
        staticSet("controller", ble);
        staticSet("active", true);
        service.onDestroy();
        verify(ble).disconnect();
        verify(ble).setSignalSpeedBlocked(false);
        assertFalse(SmoovSignalService.Companion.getActive());
        SmoovSignalService.Companion.detachActivity(owner);
    }

    private void stableSignal() throws Exception {
        sample();
        sample();
        sample();
    }

    private void sample() throws Exception {
        long now = SystemClock.elapsedRealtime();
        monitor.sample(-70, now);
        staticSet("rssi", -70);
        staticSet("rssiAt", now);
    }

    private void invoke(String name, Object... args) throws Exception {
        Method method = args.length == 0
                ? SmoovSignalService.class.getDeclaredMethod(name)
                : SmoovSignalService.class.getDeclaredMethod(name, long.class);
        method.setAccessible(true);
        method.invoke(service, args);
    }

    private void set(String name, Object value) throws Exception {
        Field field = SmoovSignalService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(service, value);
    }

    private void staticSet(String name, Object value) throws Exception {
        Field field = SmoovSignalService.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }
}
