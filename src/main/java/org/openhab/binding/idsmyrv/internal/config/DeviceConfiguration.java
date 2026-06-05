package org.openhab.binding.idsmyrv.internal.config;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.idsmyrv.internal.device.LogicalDeviceId;

/**
 * Configuration for an IDS MyRV device thing.
 * {@code address} is the last-known CAN address; the binding resolves the current address
 * from {@code mac} + {@code deviceType} + {@code deviceInstance} when available.
 *
 * @author Simon Ulbrich - Initial contribution
 */
@NonNullByDefault
public class DeviceConfiguration {

    /** Last-known CAN bus address (1-255). Updated by discovery; may change after reboot. */
    public int address = 0;

    /** Product MAC as 12 hex digits (no separators). */
    public @Nullable String mac = null;

    /** DEVICE_ID device type byte (e.g. 13 for dimmable light). */
    public int deviceType = 0;

    /** DEVICE_ID device instance (upper 4 bits of byte 6). */
    public int deviceInstance = 0;

    /** Stable logical ID segment ({@code mac + type + instance} hex). */
    public @Nullable String logicalId = null;

    /** Device capabilities byte from DEVICE_ID message (-1 = not available). */
    public int deviceCapabilities = -1;

    public boolean isValid() {
        return address >= 1 && address <= 255;
    }

    public boolean hasLogicalIdentity() {
        return mac != null && !mac.isBlank() && deviceType > 0;
    }

    public @Nullable LogicalDeviceId toLogicalDeviceId() {
        if (logicalId != null && !logicalId.isBlank()) {
            LogicalDeviceId fromSegment = LogicalDeviceId.parseThingIdSegment(logicalId);
            if (fromSegment != null) {
                return fromSegment;
            }
        }
        return LogicalDeviceId.fromConfig(mac, deviceType, deviceInstance);
    }
}
