package com.wheelchairdrivecontroller.ble;

/**
 * Identity the real remote reports to the drive after the key hand-over (SID 0x0A, PIDs 0x40/0x20/0x50),
 * taken unchanged from the captured traffic. Local use only; may later be replaced by own values
 * (e.g. an own software version and serial number) once the drive is known to accept them.
 */
final class SmoovControlUnitIdentity {
    static final byte HW_VERSION = 0x12;
    static final byte[] SW_VERSION = {0x56, 0x02, 0x00, 0x01};
    // ASCII serial number as sent by the real remote
    static final byte[] SERIAL = {
            0x30, 0x31, 0x32, 0x33, 0x33, 0x32, 0x30, 0x30, 0x30, 0x36, 0x35, 0x38
    };

    private SmoovControlUnitIdentity() {}
}
