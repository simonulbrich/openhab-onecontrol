package org.openhab.binding.idsmyrv.internal.device;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.openhab.binding.idsmyrv.internal.can.Address;
import org.openhab.binding.idsmyrv.internal.idscan.MessageType;

/**
 * Unit tests for stable logical device identity.
 */
class LogicalDeviceIdTest {

    @Test
    void testThingIdSegmentMatchesOneControlFormat() {
        MacAddress mac = MacAddress.parseHex("000A0B010001");
        assertNotNull(mac);
        LogicalDeviceId id = new LogicalDeviceId(mac, 0x0D, 1);
        assertEquals("000A0B0100010D01", id.toThingIdSegment());
    }

    @Test
    void testParseThingIdSegmentRoundTrip() {
        String segment = "AABBCCDDEEFF1302";
        LogicalDeviceId id = LogicalDeviceId.parseThingIdSegment(segment);
        assertNotNull(id);
        assertEquals(segment, id.toThingIdSegment());
        assertEquals(0x13, id.getDeviceType());
        assertEquals(2, id.getDeviceInstance());
    }

    @Test
    void testLegacyDevicePrefixNotParsedAsLogicalId() {
        assertNull(LogicalDeviceId.parseThingIdSegment("device_47"));
    }

    @Test
    void testMacFromNetworkMessage() {
        // Byte 0-1: network status + protocol version; bytes 2-7: MAC (per IDS MAC.UnloadFromMessage)
        byte[] data = new byte[] { 0x00, 0x0A, 0x00, 0x0A, 0x0B, 0x01, 0x00, 0x01 };
        MacAddress mac = MacAddress.fromNetworkMessage(MessageType.NETWORK, data);
        assertNotNull(mac);
        assertEquals("000A0B010001", mac.toStableString());
    }

    @Test
    void testRegistryAddressRemap() {
        DeviceAddressRegistry registry = new DeviceAddressRegistry();
        MacAddress mac = MacAddress.parseHex("000A0B010001");
        assertNotNull(mac);
        LogicalDeviceId id = new LogicalDeviceId(mac, 13, 1);

        byte[] network = new byte[] { 0x00, 0x0A, 0x00, 0x0A, 0x0B, 0x01, 0x00, 0x01 };
        registry.updateFromNetwork(new Address(47), MessageType.NETWORK, network);
        registry.updateFromDeviceId(new Address(47), 13, 1);

        Address resolved = registry.resolveAddress(id);
        assertNotNull(resolved, "registry should correlate NETWORK MAC with DEVICE_ID at address 47");
        assertEquals(47, resolved.getValue());

        registry.registerAddressMapping(id, new Address(52));

        Address remapped = registry.resolveAddress(id);
        assertNotNull(remapped);
        assertEquals(52, remapped.getValue());
    }
}
