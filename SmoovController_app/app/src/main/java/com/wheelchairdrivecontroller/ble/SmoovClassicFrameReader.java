package com.wheelchairdrivecontroller.ble;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

final class SmoovClassicFrameReader {

    private static final int HEADER_MARKER = 0xEF;
    private static final int HEADER_SIZE = 3;
    private static final int MAX_FRAME_LENGTH = 1024;

    private SmoovClassicFrameReader() {}

    static byte[] readFrame(InputStream input) throws IOException {
        int first;
        do {
            first = input.read();
            if (first < 0) throw new IOException("Classic-Verbindung geschlossen");
        } while (first != HEADER_MARKER);

        ByteArrayOutputStream stuffed = new ByteArrayOutputStream();
        stuffed.write(first);
        int destuffedLength = 1;
        byte[] header = new byte[HEADER_SIZE];
        header[0] = (byte) first;

        for (int i = 1; i < HEADER_SIZE; i++) {
            header[i] = (byte) readDestuffedByte(input, stuffed);
            destuffedLength++;
        }

        int declaredLength = ((header[1] & 0xFF) << 8) | (header[2] & 0xFF);
        int expectedLength = declaredLength + 1;
        if (expectedLength < HEADER_SIZE + 2 || expectedLength > MAX_FRAME_LENGTH) {
            throw new IOException("Ungültige SPP-Frame-Länge: " + expectedLength);
        }

        while (destuffedLength < expectedLength) {
            readDestuffedByte(input, stuffed);
            destuffedLength++;
        }
        return stuffed.toByteArray();
    }

    private static int readDestuffedByte(InputStream input, ByteArrayOutputStream stuffed) throws IOException {
        int value = input.read();
        if (value < 0) throw new IOException("Unvollständiger SPP-Frame");
        stuffed.write(value);
        if (value != HEADER_MARKER) return value;

        int escaped = input.read();
        if (escaped != HEADER_MARKER) {
            throw new IOException("Ungültiges DLE-Escape im SPP-Frame");
        }
        stuffed.write(escaped);
        return HEADER_MARKER;
    }
}
