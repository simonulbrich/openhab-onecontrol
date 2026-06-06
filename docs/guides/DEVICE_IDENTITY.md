# Stable Device Identity

This guide explains how the binding tracks devices across CAN bus address changes, and what it means for your OpenHAB things.

---

## The Problem: Volatile CAN Addresses

Devices on an IDS-CAN bus are assigned addresses dynamically. After a power cycle or bus reset, a device may come back at a **different address**. If an OpenHAB thing was created with a static address (e.g., `address=154`), it stops receiving updates from the device once its address changes — the thing is effectively broken until manually reconfigured.

---

## The Solution: Stable Identity

Each OneControl/IDS device broadcasts a hardware **MAC address** in its `NETWORK` message, along with a **device type** and **device instance** in its `DEVICE_ID` message. Together these three values uniquely identify the physical device regardless of its current CAN address.

```
MAC (6 bytes)  +  deviceType (1 byte)  +  deviceInstance (4 bits)
                        ↓
               LogicalDeviceId  →  Thing UID segment
                        ↓
          DeviceAddressRegistry maps  LogicalDeviceId → current CAN Address
```

The bridge maintains a `DeviceAddressRegistry` that is updated every time a `NETWORK` or `DEVICE_ID` message is received. When a device handler needs to match an incoming message, it calls `resolveDeviceAddress()` which looks up the current address from the registry (falling back to `cfg.address` if no registry entry exists yet).

---

## Thing UID Format

Things discovered from the Inbox get a stable UID segment in the format:

```
{mac12hex}{deviceTypeHex2}{instanceHex2}
```

**Example:** `0000000C06A41309`
- MAC: `00:00:00:0C:06:A4`
- Device type: `0x13` = Latching Relay
- Instance: `0x09` = instance 9

The full Thing UID looks like: `idsmyrv:latchingrelay:f54a856eaf:0000000C06A41309`

Old manually-added things use address-based IDs: `idsmyrv:light:f54a856eaf:device_92`

---

## Thing Configuration Parameters

All device thing types support these optional identity parameters (set automatically when approved from the Inbox):

| Parameter | Type | Description |
|-----------|------|-------------|
| `address` | integer | Last-known CAN address (1–255). Used as fallback when registry has no entry. |
| `mac` | text | Product MAC as 12 hex digits without separators (e.g., `0000000C06A4`). |
| `deviceType` | integer | DEVICE_ID device type byte (e.g., `0x13` = 19 for Latching Relay). |
| `deviceInstance` | integer | DEVICE_ID device instance. |
| `logicalId` | text | Combined stable ID (`mac + type + instance` hex, same as UID segment). |
| `deviceCapabilities` | integer | Capabilities byte from DEVICE_ID (used by Latching Relay to enable position control). |

When `logicalId` (or `mac` + `deviceType` + `deviceInstance`) is set, the handler uses the registry to resolve the current address dynamically. When only `address` is set, the handler uses that static address with no automatic tracking.

---

## Discovery Behavior

When the binding discovers a device, it:

1. Collects the MAC from the `NETWORK` message.
2. Collects device type and instance from the `DEVICE_ID` message.
3. Waits until **both** are available before publishing a discovery result.
4. Creates a `ThingUID` using the stable segment format.
5. Sets all identity parameters (`address`, `mac`, `deviceType`, `deviceInstance`, `logicalId`) in the discovery result configuration.

The `address` in the discovery result is the device's **current** CAN address at the time of discovery. It is used as the initial value and as a fallback if the registry hasn't been populated yet on a fresh restart.

---

## Migrating from Address-Based Things

If you have old things with IDs like `device_92` (created before stable identity), they will not track address changes. To migrate:

1. Delete the old address-based things from **Settings → Things**.
2. Wait for the discovery service to re-discover the devices (this happens on bridge reconnect/restart, or within a minute of the bridge coming online).
3. Approve the new stable-identity things from **Settings → Things → Inbox**.
4. Re-link your existing items to the new things' channels (**Settings → Items → [item] → Channel Links**).

> **Tip:** Your item names and states are preserved. Only the channel link needs updating. The new stable-identity thing will have the same channels as the old one.

---

## Address Registry Lifecycle

The `DeviceAddressRegistry` is an in-memory structure on the bridge handler. It is populated during the initial scan after bridge startup and updated whenever a device sends a `NETWORK` or `DEVICE_ID` broadcast.

- **On restart:** The registry starts empty. The `address` field in config is used as the fallback until the first `NETWORK`/`DEVICE_ID` messages arrive. This happens within seconds of CAN bus connect.
- **Address change:** When a `DEVICE_ID` arrives from an address that maps to an already-known `LogicalDeviceId`, the registry updates the mapping and logs an info message.
- **Unregistered devices:** Things configured with only `address` (no `mac`/`logicalId`) always resolve to their static address — no registry lookup.

---

## Troubleshooting

### Thing stopped receiving updates after power cycle

The device's CAN address changed. If the thing was created from the Inbox (stable identity), the registry will update automatically once the device sends `NETWORK` + `DEVICE_ID` again (usually within seconds of CAN bus connect).

If the thing was created manually with only `address`, it won't auto-update. Delete and re-discover via Inbox.

### Temperature / state unchanged for a long time

This is often expected behavior: the binding only generates an `ItemStateChangedEvent` when the value actually changes. If the device reports the same value as what's already in the item state, there is no event. The binding IS reading the device; the value just hasn't changed.

### `HANDLER_MISSING_ERROR` on deleted things

When a thing is deleted while items are still linked to it, OpenHAB may show stale link entries. Remove them in **Settings → Items** and re-link to the new things.

### Debug: confirm device identity messages

Enable debug logging in the OpenHAB console:

```
log:set DEBUG org.openhab.binding.idsmyrv
log:tail
```

Look for lines containing `DeviceAddressRegistry` to see registry updates, and `LogicalDeviceId` to see stable identity resolution.

---

**Related:** [QUICK_START.md](QUICK_START.md) · [GATEWAY_TROUBLESHOOTING.md](GATEWAY_TROUBLESHOOTING.md) · [AGENTS.md](../../AGENTS.md)
