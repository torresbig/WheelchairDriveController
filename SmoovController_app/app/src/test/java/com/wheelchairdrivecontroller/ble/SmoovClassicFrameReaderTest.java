package com.wheelchairdrivecontroller.ble;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import com.wheelchairdrivecontroller.crypto.SmoovPacketBuilder;
import com.wheelchairdrivecontroller.crypto.SmoovProtocol;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.util.Arrays;

public class SmoovClassicFrameReaderTest {

    @Test
    public void readsStuffedClassicFrameFromStream() throws Exception {
        byte[] packet = new SmoovPacketBuilder().buildStartPairingProcessPacket();
        packet[packet.length - 1] = (byte) 0xEF;
        byte[] expected = SmoovProtocol.encodeLightPacket(packet, (byte) 0);

        byte[] actual = SmoovClassicFrameReader.readFrame(new ByteArrayInputStream(expected));

        assertArrayEquals(expected, actual);
        byte[] frame = SmoovProtocol.verifyAndDestuff(actual);
        assertEquals(SmoovProtocol.HEADER_MARKER, frame[0]);
        assertArrayEquals(packet, Arrays.copyOfRange(
                SmoovProtocol.lightDecrypt(frame, (byte) 0),
                SmoovProtocol.HEADER_SIZE,
                frame.length - SmoovProtocol.CRC_SIZE));
    }

    @Test
    public void legacySocReadUsesPreProtocolHeaderAndLegacyParameter() {
        byte[] packet = new SmoovPacketBuilder().buildClassicReadSocPacket();

        assertEquals(SmoovProtocol.SPP_HEADER_SIZE_NO_PROT, packet.length);
        assertEquals((byte) 0x08, packet[3]);
        assertEquals((byte) 0x11, packet[4]);
    }

    @Test
    public void genericAckConfirmsPairingStartInsteadOfExpectingRequestPidEcho() {
        assertEquals(true, SmoovClassicController.isPositivePairingStartAck(
                (byte) 0x01, (byte) 0xFF, new byte[]{SmoovProtocol.ACK}));
        assertEquals(false, SmoovClassicController.isPositivePairingStartAck(
                (byte) 0x01, (byte) 0xFF, new byte[]{(byte) 0x80}));
        assertEquals(false, SmoovClassicController.isPositivePairingStartAck(
                (byte) 0x01, (byte) 0xC0, new byte[]{SmoovProtocol.ACK}));
    }
}
