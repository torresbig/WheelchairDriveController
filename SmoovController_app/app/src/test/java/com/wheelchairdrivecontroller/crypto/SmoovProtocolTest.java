package com.wheelchairdrivecontroller.crypto;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.util.Arrays;
import org.junit.Test;

public class SmoovProtocolTest {

    @Test
    public void lightPacketRoundTripsForShortPairingMessages() {
        byte[] spp = new SmoovPacketBuilder().buildStartPairingProcessPacket();

        byte[] wire = SmoovProtocol.encodeLightPacket(spp, (byte) 0x8B);
        byte[] frame = SmoovProtocol.verifyAndDestuff(wire);
        assertEquals(SmoovProtocol.SPP_HEADER_SIZE_NO_PROT, spp.length);
        assertNotNull(frame);
        byte[] decrypted = SmoovProtocol.lightDecrypt(frame, (byte) 0x8B);
        assertArrayEquals(spp, Arrays.copyOfRange(
                decrypted,
                SmoovProtocol.HEADER_SIZE,
                decrypted.length - SmoovProtocol.CRC_SIZE));
    }

    @Test
    public void keyPacketUsesControlUnitOwnerFromOfficialProtocol() {
        byte[] key = new byte[16];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) i;
        }
        byte[] packet = new SmoovPacketBuilder().buildWriteControlUnitEncryptionKeyPacket(key);

        assertEquals(23, packet.length);
        assertEquals(SmoovProtocol.PROTOCOL_ID_STANDARD, packet[0]);
        assertEquals((byte) 0x80, packet[SmoovProtocol.POS_TELEGRAM_ID]);
        assertEquals(SmoovProtocol.SRC_ID_SMARTPHONE, packet[SmoovProtocol.POS_SOURCE_ID]);
        assertEquals(SmoovProtocol.DEST_ID_SMOOV, packet[SmoovProtocol.POS_DEST_ID]);
        assertEquals(SmoovProtocol.SERVICE_ID_PAIRING, packet[4]);
        assertEquals(SmoovProtocol.PID_PAIRING_PROCESS, packet[5]);
        assertEquals(SmoovProtocol.KEY_OWNER_CONTROL_UNIT, packet[6]);
        assertArrayEquals(key, Arrays.copyOfRange(packet, 7, packet.length));
        assertEquals((byte) 0xFF, SmoovProtocol.PID_ACKNOWLEDGE);
    }

    @Test
    public void batteryReadUsesSocParameter() {
        byte[] packet = new SmoovPacketBuilder().buildReadSoc();

        assertEquals(SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT, packet.length);
        assertEquals(6, packet.length);
        assertEquals(SmoovProtocol.PROTOCOL_ID_STANDARD, packet[SmoovProtocol.POS_PROTOCOL_ID]);
        assertEquals(SmoovProtocol.SRC_ID_SMARTPHONE, packet[SmoovProtocol.POS_SOURCE_ID]);
        assertEquals(SmoovProtocol.DEST_ID_SMOOV, packet[SmoovProtocol.POS_DEST_ID]);
        assertEquals(SmoovProtocol.SERVICE_ID_BAT_MGMT, packet[SmoovProtocol.POS_SERVICE_ID]);
        assertEquals(SmoovProtocol.PID_READ_SOC, packet[SmoovProtocol.POS_PARAM_ID]);
        assertEquals((byte) 0x11, packet[SmoovProtocol.POS_PARAM_ID]);
    }

    @Test
    public void currentSpeedReadUsesObservedOriginalAppHeader() {
        assertArrayEquals(new byte[]{1, (byte) 0x80, 5, 1, 1, (byte) 0xd1},
                new SmoovPacketBuilder().buildReadObservedCurrentSystemValues());
    }

    @Test
    public void packetBuilderCanRestartTelegramIdsForANewCommunicationSession() {
        SmoovPacketBuilder builder = new SmoovPacketBuilder();
        builder.buildReadSoc();
        builder.resetTelegramId();

        byte[] firstPacket = builder.buildReadSoc();

        assertEquals((byte) 0x80, firstPacket[SmoovProtocol.POS_TELEGRAM_ID]);
    }

    @Test
    public void controlUnitSpeedStepsMatchCapturedHeaderAndShareTelegramIds() {
        SmoovPacketBuilder.resetControlUnitTelegramId(0x80);
        byte[] plus = SmoovPacketBuilder.forControlUnit().buildWriteRemoteSpeed32((byte) 1);
        byte[] minus = SmoovPacketBuilder.forControlUnit().buildWriteRemoteSpeed32((byte) -1);

        assertArrayEquals(new byte[] {
                1, (byte) 0x80, 4, 0, 1, (byte) 0xE2, 1
        }, plus);
        assertArrayEquals(new byte[] {
                1, (byte) 0x81, 4, 0, 1, (byte) 0xE2, (byte) 0xFF
        }, minus);
    }

    @Test
    public void controlUnitTelegramIdsWrapToTheProtocolRange() {
        SmoovPacketBuilder.resetControlUnitTelegramId(0xFF);

        assertEquals((byte) 0xFF, SmoovPacketBuilder.nextControlUnitTelegramId());
        assertEquals((byte) 0x80, SmoovPacketBuilder.nextControlUnitTelegramId());
    }

    @Test
    public void startPairingPacketUsesPreAesDriveControlCommand() {
        byte[] packet = new SmoovPacketBuilder().buildStartPairingProcessPacket();

        assertEquals(SmoovProtocol.SPP_HEADER_SIZE_NO_PROT, packet.length);
        assertEquals(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, packet[SmoovProtocol.POS_SERVICE_ID_NO_PROT]);
        assertEquals(SmoovProtocol.PID_START_PAIRING_PROCESS, packet[SmoovProtocol.POS_PARAM_ID_NO_PROT]);
    }

    @Test
    public void pairingStatusReadUsesEncryptedProtocolHeader() {
        byte[] packet = new SmoovPacketBuilder().buildReadPairingProcessStatePacketAes();

        assertEquals(SmoovProtocol.SPP_HEADER_SIZE_WITH_PROT, packet.length);
        assertEquals(SmoovProtocol.PROTOCOL_ID_STANDARD, packet[SmoovProtocol.POS_PROTOCOL_ID]);
        assertEquals(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, packet[SmoovProtocol.POS_SERVICE_ID]);
        assertEquals(SmoovProtocol.PID_READ_PAIRING_PROCESS_STATE, packet[SmoovProtocol.POS_PARAM_ID]);
    }

    @Test
    public void pairingStatusReadKeepsClassicLightPacketHeader() {
        byte[] packet = new SmoovPacketBuilder().buildReadPairingProcessStatePacket();

        assertEquals(SmoovProtocol.SPP_HEADER_SIZE_NO_PROT, packet.length);
        assertEquals(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, packet[SmoovProtocol.POS_SERVICE_ID_NO_PROT]);
        assertEquals(SmoovProtocol.PID_READ_PAIRING_PROCESS_STATE, packet[SmoovProtocol.POS_PARAM_ID_NO_PROT]);
    }

    @Test
    public void aesPacketRoundTripsForControlCommands() {
        byte[] key = new byte[16];
        byte[] spp = new SmoovPacketBuilder().buildWriteSystemMode(SmoovProtocol.SYSTEM_MODE_ACTIVE);

        byte[] wire = new SmoovEncryptor(key).encryptPacket(spp);

        assertArrayEquals(spp, new SmoovDecryptor(key).decryptPacket(wire));
    }

    @Test
    public void aesFrameDoesNotContainAnExtraTrailingByte() {
        byte[] key = new byte[16];
        SmoovPacketBuilder builder = new SmoovPacketBuilder();
        byte[] spp = builder.buildReadSoc();

        SmoovEncryptor.EncryptedResult encrypted = new SmoovEncryptor(key).encryptVerbose(spp);

        assertEquals(37, encrypted.rawPacket.length);
        assertEquals(encrypted.frameLength + 1, encrypted.rawPacket.length);
        assertEquals(encrypted.frameLength, ((encrypted.rawPacket[1] & 0xFF) << 8)
                | (encrypted.rawPacket[2] & 0xFF));
        assertEquals(encrypted.crc, SmoovProtocol.calculateCrc(encrypted.rawPacket, encrypted.frameLength - 1));

        byte[] controlUnitKeyPacket =
                builder.buildWriteControlUnitEncryptionKeyPacket(new byte[16]);
        SmoovEncryptor.EncryptedResult encryptedKey =
                new SmoovEncryptor(key).encryptVerbose(controlUnitKeyPacket);
        assertEquals(53, encryptedKey.rawPacket.length);
    }

    @Test
    public void observedControlUnitPairingProbeUsesCapturedHeaderAndNoPayload() {
        byte[] probe = SmoovPacketBuilder.buildObservedControlUnitPairingProbe();
        assertArrayEquals(new byte[]{1, (byte) 0x80, 4, 0, 0x18, 0x11}, probe);

        byte[] key = new byte[16];
        byte[] wire = new SmoovEncryptor(key).encryptPacket(probe);
        assertArrayEquals(probe, new SmoovDecryptor(key).decryptPacket(wire));
    }

    @Test
    public void observedControlEndpointResponseProducesOneCorrelatedAck() {
        byte[] response = {
                1, (byte) 0x80, 1, 4, 0x18, 0x12,
                0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15
        };

        assertArrayEquals(new byte[]{1, (byte) 0x80, 4, 0, 0x18, (byte) 0xFF, 0},
                SmoovPacketBuilder.buildObservedControlEndpointAck(response));
    }

    @Test
    public void observedControlEndpointAckRejectsUncorrelatedOrMalformedResponses() {
        byte[] response = {
                1, (byte) 0x80, 1, 4, 0x18, 0x12,
                0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15
        };

        assertNull(SmoovPacketBuilder.buildObservedControlEndpointAck(null));
        assertNull(SmoovPacketBuilder.buildObservedControlEndpointAck(Arrays.copyOf(response, response.length - 1)));
        assertNull(SmoovPacketBuilder.buildObservedControlEndpointAck(Arrays.copyOf(response, response.length + 1)));

        int[] headerPositions = {0, 1, 2, 3, 4, 5};
        for (int position : headerPositions) {
            byte[] mismatched = response.clone();
            mismatched[position]++;
            assertNull(SmoovPacketBuilder.buildObservedControlEndpointAck(mismatched));
        }
    }

    @Test
    public void controlUnitStopCommandHasCorrectHeaderAndPayload() {
        SmoovPacketBuilder.resetControlUnitTelegramId(0x81);
        SmoovPacketBuilder builder = SmoovPacketBuilder.forControlUnit();

        byte[] stopA = builder.buildWriteRemoteStop32(SmoovPacketBuilder.F2_PAYLOAD_VARIANT_A);
        byte[] stopB = builder.buildWriteRemoteStop32(SmoovPacketBuilder.F2_PAYLOAD_VARIANT_B);

        // Check SPP header: ProtoID=1, TID=0x81/0x82, SRC=0x04, DST=0x00, SID=0x01, PID=0xF2
        assertEquals(SmoovProtocol.PROTOCOL_ID_STANDARD, stopA[SmoovProtocol.POS_PROTOCOL_ID]);
        assertEquals(SmoovProtocol.SRC_ID_ECS, stopA[SmoovProtocol.POS_SOURCE_ID]);
        assertEquals(SmoovProtocol.DEST_ID_REMOTE_TRAFFIC, stopA[SmoovProtocol.POS_DEST_ID]);
        assertEquals(SmoovProtocol.SERVICE_ID_DRIVE_CTRL, stopA[SmoovProtocol.POS_SERVICE_ID]);
        assertEquals((byte) 0xF2, stopA[SmoovProtocol.POS_PARAM_ID]);

        // Check payload length = 3 bytes
        int payloadStart = SmoovProtocol.POS_PAYLOAD;
        assertEquals(3, stopA.length - payloadStart);
        assertEquals(3, stopB.length - payloadStart);

        // Check payload matches variant
        assertArrayEquals(SmoovPacketBuilder.F2_PAYLOAD_VARIANT_A, Arrays.copyOfRange(stopA, payloadStart, stopA.length));
        assertArrayEquals(SmoovPacketBuilder.F2_PAYLOAD_VARIANT_B, Arrays.copyOfRange(stopB, payloadStart, stopB.length));

        // Check telegram IDs increment
        assertEquals(0x81, stopA[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF);
        assertEquals(0x82, stopB[SmoovProtocol.POS_TELEGRAM_ID] & 0xFF);
    }

    @Test
    public void controlUnitStopCommandRejectsInvalidPayloadLength() {
        SmoovPacketBuilder builder = SmoovPacketBuilder.forControlUnit();

        try {
            builder.buildWriteRemoteStop32(new byte[2]);
            fail("Expected IllegalArgumentException for 2-byte payload");
        } catch (IllegalArgumentException e) {
            // expected
        }

        try {
            builder.buildWriteRemoteStop32(new byte[4]);
            fail("Expected IllegalArgumentException for 4-byte payload");
        } catch (IllegalArgumentException e) {
            // expected
        }

        try {
            builder.buildWriteRemoteStop32(null);
            fail("Expected IllegalArgumentException for null payload");
        } catch (IllegalArgumentException e) {
            // expected
        }
    }

}
