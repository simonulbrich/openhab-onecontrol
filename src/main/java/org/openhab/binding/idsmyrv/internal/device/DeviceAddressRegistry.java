package org.openhab.binding.idsmyrv.internal.device;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.idsmyrv.internal.can.Address;
import org.openhab.binding.idsmyrv.internal.idscan.MessageType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Maps stable {@link LogicalDeviceId} to the current volatile CAN bus address.
 * Updated from NETWORK (MAC) and DEVICE_ID (type/instance) messages.
 */
@NonNullByDefault
public class DeviceAddressRegistry {

    private static final Logger logger = LoggerFactory.getLogger(DeviceAddressRegistry.class);

    private final Map<LogicalDeviceId, Address> logicalToAddress = new ConcurrentHashMap<>();
    private final Map<Address, LogicalDeviceId> addressToLogical = new ConcurrentHashMap<>();
    /** Partial identity keyed by CAN address until DEVICE_ID is received. */
    private final Map<Address, MacAddress> addressToMac = new ConcurrentHashMap<>();
    private final Map<Address, PartialDeviceId> addressToPartialId = new ConcurrentHashMap<>();

    private static final class PartialDeviceId {
        final int deviceType;
        final int deviceInstance;

        PartialDeviceId(int deviceType, int deviceInstance) {
            this.deviceType = deviceType;
            this.deviceInstance = deviceInstance;
        }
    }

    /**
     * Record MAC from a NETWORK message at the given source address.
     */
    public void updateFromNetwork(Address sourceAddress, MessageType messageType, byte[] data) {
        MacAddress mac = MacAddress.fromNetworkMessage(messageType, data);
        if (mac == null) {
            return;
        }
        addressToMac.put(sourceAddress, mac);
        tryCompleteRegistration(sourceAddress);
    }

    /**
     * Record device type/instance from a DEVICE_ID message at the given source address.
     */
    public void updateFromDeviceId(Address sourceAddress, int deviceType, int deviceInstance) {
        if (deviceType <= 0) {
            return;
        }
        addressToPartialId.put(sourceAddress, new PartialDeviceId(deviceType, deviceInstance));
        tryCompleteRegistration(sourceAddress);
    }

    private void tryCompleteRegistration(Address address) {
        MacAddress mac = addressToMac.get(address);
        PartialDeviceId partial = addressToPartialId.get(address);
        if (mac == null || partial == null) {
            return;
        }
        LogicalDeviceId logicalId = new LogicalDeviceId(mac, partial.deviceType, partial.deviceInstance);
        registerAddressMapping(logicalId, address);
    }

    public void registerAddressMapping(LogicalDeviceId logicalId, Address address) {
        Address previous = logicalToAddress.put(logicalId, address);
        addressToLogical.put(address, logicalId);
        if (previous != null && !previous.equals(address)) {
            addressToLogical.remove(previous);
            logger.info("Logical device {} CAN address changed: {} -> {}", logicalId, previous.getValue(),
                    address.getValue());
        }
    }

    public @Nullable Address resolveAddress(@Nullable LogicalDeviceId logicalId) {
        if (logicalId == null) {
            return null;
        }
        return logicalToAddress.get(logicalId);
    }

    public @Nullable LogicalDeviceId getLogicalId(Address address) {
        return addressToLogical.get(address);
    }

    public void clear() {
        logicalToAddress.clear();
        addressToLogical.clear();
        addressToMac.clear();
        addressToPartialId.clear();
    }
}
