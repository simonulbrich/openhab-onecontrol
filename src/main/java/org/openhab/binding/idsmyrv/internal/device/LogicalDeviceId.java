package org.openhab.binding.idsmyrv.internal.device;

import java.util.Locale;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Stable device identity: product MAC + device type + device instance.
 * Matches OneControl {@code OpenHABThing} UID segment format.
 */
@NonNullByDefault
public final class LogicalDeviceId {

    private final MacAddress mac;
    private final int deviceType;
    private final int deviceInstance;

    public LogicalDeviceId(MacAddress mac, int deviceType, int deviceInstance) {
        this.mac = mac;
        this.deviceType = deviceType & 0xFF;
        this.deviceInstance = deviceInstance & 0x0F;
    }

    public static @Nullable LogicalDeviceId fromConfig(@Nullable String macHex, int deviceType, int deviceInstance) {
        MacAddress mac = MacAddress.parseHex(macHex != null ? macHex : "");
        if (mac == null || deviceType <= 0) {
            return null;
        }
        return new LogicalDeviceId(mac, deviceType, deviceInstance);
    }

    public static @Nullable LogicalDeviceId parseThingIdSegment(String segment) {
        if (segment == null || segment.length() < 14 || segment.startsWith("device_")) {
            return null;
        }
        // MAC (12 hex) + deviceType (2 hex) + instance (2 hex)
        if (segment.length() < 16) {
            return null;
        }
        String macPart = segment.substring(0, 12);
        MacAddress mac = MacAddress.parseHex(macPart);
        if (mac == null) {
            return null;
        }
        try {
            int type = Integer.parseInt(segment.substring(12, 14), 16);
            int instance = Integer.parseInt(segment.substring(14, 16), 16);
            return new LogicalDeviceId(mac, type, instance);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * OpenHAB thing ID segment: {@code {macHex12}{deviceTypeHex2}{instanceHex2}}.
     */
    public String toThingIdSegment() {
        return mac.toStableString() + String.format(Locale.ROOT, "%02X%02X", deviceType, deviceInstance);
    }

    public String toLogicalIdString() {
        return toThingIdSegment();
    }

    public MacAddress getMac() {
        return mac;
    }

    public int getDeviceType() {
        return deviceType;
    }

    public int getDeviceInstance() {
        return deviceInstance;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof LogicalDeviceId other)) {
            return false;
        }
        return deviceType == other.deviceType && deviceInstance == other.deviceInstance && mac.equals(other.mac);
    }

    @Override
    public int hashCode() {
        return Objects.hash(mac, deviceType, deviceInstance);
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "LogicalDeviceId[%s type=0x%02X inst=%d]", mac.toStableString(), deviceType,
                deviceInstance);
    }
}
