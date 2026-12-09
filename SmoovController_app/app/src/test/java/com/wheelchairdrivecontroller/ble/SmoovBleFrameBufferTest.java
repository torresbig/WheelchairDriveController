package com.wheelchairdrivecontroller.ble;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import com.wheelchairdrivecontroller.crypto.SmoovProtocol;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class SmoovBleFrameBufferTest {
    private byte[] frame() {
        byte[] raw = new byte[37];
        raw[0] = SmoovProtocol.HEADER_MARKER;
        raw[2] = 36;
        raw[20] = SmoovProtocol.HEADER_MARKER;
        return SmoovProtocol.addDelimiters(raw);
    }

    @Test
    public void reassemblesNotificationsSplitInsideEscapeAndExtractsMultipleFrames() {
        byte[] frame = frame();
        byte[] twoFrames = new byte[frame.length * 2];
        System.arraycopy(frame, 0, twoFrames, 0, frame.length);
        System.arraycopy(frame, 0, twoFrames, frame.length, frame.length);
        SmoovBleFrameBuffer buffer = new SmoovBleFrameBuffer();

        assertEquals(0, buffer.append(Arrays.copyOfRange(twoFrames, 0, 21)).size());
        List<byte[]> completed = buffer.append(Arrays.copyOfRange(twoFrames, 21, twoFrames.length));

        assertEquals(2, completed.size());
        assertArrayEquals(frame, completed.get(0));
        assertArrayEquals(frame, completed.get(1));
    }

    @Test
    public void rejectsMalformedEscapeAndCanReadNextFrame() {
        SmoovBleFrameBuffer buffer = new SmoovBleFrameBuffer();
        try {
            buffer.append(new byte[]{(byte) 0xEF, 0, 36, (byte) 0xEF, 0});
            fail("Malformed escape must be rejected");
        } catch (IllegalArgumentException expected) {
            assertEquals(1, buffer.append(frame()).size());
        }
    }

    @Test
    public void rejectsOutOfRangeFrameLength() {
        SmoovBleFrameBuffer buffer = new SmoovBleFrameBuffer();
        try {
            buffer.append(new byte[]{(byte) 0xEF, 0x02, 0x00});
            fail("Oversized frame must be rejected");
        } catch (IllegalArgumentException expected) {
            assertEquals(1, buffer.append(frame()).size());
        }
    }

    @Test
    public void preservesShortNonAesFramesForDiagnosis() {
        byte[] lightFrame = SmoovProtocol.encodeLightPacket(
                new byte[]{(byte) 0x80, 1, 4, 0x18, (byte) 0xFF}, (byte) 0);
        List<byte[]> completed = new SmoovBleFrameBuffer().append(lightFrame);
        assertEquals(1, completed.size());
        assertArrayEquals(lightFrame, completed.get(0));
    }
}
