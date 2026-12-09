package com.wheelchairdrivecontroller.ble;

import com.wheelchairdrivecontroller.crypto.SmoovProtocol;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

final class SmoovBleFrameBuffer {
    private final ByteArrayOutputStream stuffed = new ByteArrayOutputStream();
    private final byte[] header = new byte[SmoovProtocol.HEADER_SIZE];
    private int decodedLength;
    private int expectedLength;
    private boolean escapePending;

    List<byte[]> append(byte[] chunk) {
        List<byte[]> frames = new ArrayList<>();
        for (byte value : chunk) {
            if (decodedLength == 0) {
                if (value != SmoovProtocol.HEADER_MARKER) {
                    reset();
                    throw new IllegalArgumentException("Frame-Startmarker fehlt");
                }
                stuffed.write(value);
                header[0] = value;
                decodedLength = 1;
                continue;
            }
            stuffed.write(value);
            if (escapePending) {
                if (value != SmoovProtocol.HEADER_MARKER) {
                    reset();
                    throw new IllegalArgumentException("Ungültiges Frame-Escape");
                }
                escapePending = false;
            } else if (value == SmoovProtocol.HEADER_MARKER) {
                escapePending = true;
                continue;
            }
            if (decodedLength < header.length) header[decodedLength] = value;
            decodedLength++;
            if (decodedLength == header.length) {
                int declared = ((header[1] & 0xFF) << 8) | (header[2] & 0xFF);
                expectedLength = declared + 1;
                if (expectedLength < SmoovProtocol.MIN_LIGHT_PACKET_LENGTH
                        || declared > SmoovProtocol.MAX_FRAME_LENGTH) {
                    reset();
                    throw new IllegalArgumentException("Ungültige Frame-Länge");
                }
            }
            if (expectedLength > 0 && decodedLength == expectedLength) {
                frames.add(stuffed.toByteArray());
                reset();
            }
        }
        return frames;
    }

    void reset() {
        stuffed.reset();
        decodedLength = 0;
        expectedLength = 0;
        escapePending = false;
    }
}
