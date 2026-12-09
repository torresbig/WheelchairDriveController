package com.wheelchairdrivecontroller.ble;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class SmoovSocRequestTest {
    @Test
    public void onlyOneInitialReadPerConnectionAndRearmsOnReconnect() {
        SmoovSocRequest request = new SmoovSocRequest();
        request.start(0x80);
        assertTrue(request.isStarted());
        assertTrue(request.isPending());
        try {
            request.start(0x81);
            fail("A connection must not start a second initial SOC request");
        } catch (IllegalStateException expected) {
            request.reset();
        }
        request.start(0x80);
        assertTrue(request.isPending());
    }

    @Test
    public void initialResponseMustMatchRequestAndDeviceRoles() {
        SmoovSocRequest request = new SmoovSocRequest();
        request.start(0x80);
        assertFalse(request.matchesResponse(0x81, 1, 5));
        assertFalse(request.matchesResponse(0x80, 4, 5));
        assertFalse(request.matchesResponse(0x80, 1, 4));
        assertTrue(request.matchesResponse(0x80, 1, 5));
        request.complete();
        assertFalse(request.matchesResponse(0x80, 1, 5));
        assertTrue(request.isStarted());
    }
}
