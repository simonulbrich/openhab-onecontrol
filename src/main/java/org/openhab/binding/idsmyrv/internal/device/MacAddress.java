package org.openhab.binding.idsmyrv.internal.device;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.idsmyrv.internal.idscan.MessageType;

/**
 * 6-byte product MAC from IDS-CAN NETWORK messages (bytes 2-7 of an 8-byte payload).
 */
@NonNullByDefault
public final class MacAddress {

    private final byte[] bytes;

    private MacAddress(byte[] bytes) {
        this.bytes = bytes.clone();
    }

    public static @Nullable MacAddress fromNetworkMessage(MessageType messageType, byte[] data) {
        if (messageType != MessageType.NETWORK || data.length < 8) {
            return null;
        }
        byte[] mac = new byte[6];
        System.arraycopy(data, 2, mac, 0, 6);
        if (isZero(mac)) {
            return null;
        }
        return new MacAddress(mac);
    }

    public static @Nullable MacAddress parseHex(String hex) {
        if (hex == null || hex.isEmpty()) {
            return null;
        }
        String cleaned = hex.replace(":", "").replace("-", "").toUpperCase(Locale.ROOT);
        if (cleaned.length() != 12) {
            return null;
        }
        byte[] mac = new byte[6];
        try {
            for (int i = 0; i < 6; i++) {
                mac[i] = (byte) Integer.parseInt(cleaned.substring(i * 2, i * 2 + 2), 16);
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return new MacAddress(mac);
    }

    /** Hex string without separators (matches OneControl OpenHABThing UID format). */
    public String toStableString() {
        StringBuilder sb = new StringBuilder(12);
        for (byte b : bytes) {
            sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
    }

    public byte[] getBytes() {
        return bytes.clone();
    }

    private static boolean isZero(byte[] mac) {
        for (byte b : mac) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof MacAddress other)) {
            return false;
        }
        return Arrays.equals(bytes, other.bytes);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(String.format("%02X", bytes[i] & 0xFF));
        }
        return sb.toString();
    }
}
