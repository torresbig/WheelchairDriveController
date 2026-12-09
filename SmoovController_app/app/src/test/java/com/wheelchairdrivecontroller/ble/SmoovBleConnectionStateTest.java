package com.wheelchairdrivecontroller.ble;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SmoovBleConnectionStateTest {
    @Test
    public void powerUnitConnectionDoesNotDependOnControlUnitPairing() {
        assertEquals(SmoovBleController.ConnectionState.CONNECTED,
                SmoovBleController.connectionStateFor(false, true, false, true));
    }

    @Test
    public void endpointSwitchStaysDisconnectingUntilPowerUnitIsClosed() {
        assertEquals(SmoovBleController.ConnectionState.DISCONNECTING,
                SmoovBleController.connectionStateFor(true, true, false, true));
        assertEquals(SmoovBleController.ConnectionState.CONNECTING,
                SmoovBleController.connectionStateFor(false, false, false, true));
        assertEquals(SmoovBleController.ConnectionState.CONNECTED,
                SmoovBleController.connectionStateFor(false, false, true, true));
        assertEquals(SmoovBleController.ConnectionState.DISCONNECTED,
                SmoovBleController.connectionStateFor(false, false, false, false));
    }
}
