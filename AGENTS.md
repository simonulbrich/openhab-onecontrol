# AI Agent Context

This file provides context for AI coding assistants (Cursor, Copilot, etc.) working on the IDS MyRV OpenHAB binding.

---

## Documentation Maintenance Rule

**Every time you make a code change, update the documentation.** This is not optional.

After any substantive change:

1. **Update `AGENTS.md`** — reflect new packages, files, conventions, or behaviors.
2. **Update `README.md`** — if the feature set, architecture, or configuration changed.
3. **Update the relevant guide in `docs/guides/`** — if user-facing behavior changed (discovery, config, channels, deployment).
4. **Update `DOCS_INDEX.md`** — if new files were added or the project structure changed.
5. **Run `mvn clean test`** before declaring a change complete.

When in doubt, ask: "If someone read only the docs, would they understand this change?" If no, update the docs.

---

## Project Overview

**What it is:** An OpenHAB 5 binding for controlling IDS MyRV / OneControl RV systems over CAN bus. Controls lights, relays, tank sensors, HVAC, and other devices using the IDS-CAN protocol.

**Tech stack:** Java 21, Maven, OpenHAB 5 (OSGi bundle)

**Connection modes:** TCP gateway (CAN-to-Ethernet) or SocketCAN (USB CAN adapter on Linux)

---

## Project Structure

```
openhab-binding/
├── pom.xml                    # Maven build (OpenHAB 5.0.2)
├── src/main/java/.../internal/
│   ├── can/                   # CAN layer: CANMessage, CANID, Address
│   ├── protocol/              # COBS encoder/decoder, CRC8
│   ├── gateway/               # CANConnection, GatewayClient, SocketCANClient
│   ├── idscan/                # IDS-CAN: IDSMessage, SessionManager, CommandBuilder, DeviceType
│   ├── device/                # Stable identity: MacAddress, LogicalDeviceId, DeviceAddressRegistry
│   ├── config/                # Thing configs: DeviceConfiguration, LightConfiguration
│   ├── handler/               # Bridge + device handlers (BaseIDSMyRVDeviceHandler, LightHandler, etc.)
│   └── discovery/             # IDSMyRVDeviceDiscoveryService, DiscoveryService
├── src/main/resources/OH-INF/
│   ├── thing/thing-types.xml   # Thing definitions, channels, config parameters
│   └── binding/binding.xml
├── src/test/java/             # Unit tests (~111 tests)
├── docs/guides/               # User guides (SETUP, DEPLOYMENT, QUICK_START, DEVICE_IDENTITY)
├── docs/reference/            # Protocol reference (MESSAGE_TYPES, SESSION_FLOW)
└── scripts/                   # setup-and-test.sh, set-java21.sh, troubleshoot.sh
```

---

## Protocol Layers

1. **CAN** (`can/`) — Raw CAN frames: CANID, Address, payload
2. **COBS** (`protocol/`) — Framing: COBSEncoder, COBSDecoder, CRC8 checksum
3. **IDS-CAN** (`idscan/`) — Application protocol: messages, sessions, commands, device types
4. **Device Identity** (`device/`) — Stable MAC-based device identity, address registry
5. **OpenHAB** (`handler/`, `discovery/`) — Thing handlers, channels, discovery

When changing protocol behavior, check `docs/reference/` and existing unit tests.

---

## Stable Device Identity System

CAN bus addresses are volatile — devices may get different addresses after a power cycle or bus reset. The binding resolves this with a stable identity layer.

**How it works:**
- Each physical device has a 6-byte MAC from its `NETWORK` message.
- Combined with `deviceType` (from `DEVICE_ID`) and `deviceInstance`, this forms a `LogicalDeviceId`.
- `DeviceAddressRegistry` (in bridge handler) maps `LogicalDeviceId → current CAN Address`.
- `BaseIDSMyRVDeviceHandler.resolveDeviceAddress(cfg)` uses the registry before falling back to `cfg.address`.
- `isMessageForDevice(source, cfg)` compares the resolved address against the message source.

**Thing UID format:** `{mac12hex}{deviceTypeHex2}{instanceHex2}` (e.g. `0000000C06A41309` = MAC `00:00:00:0C:06:A4`, type `0x13`, instance `0x09`).

**Config parameters** (all optional — fall back to `address` if absent):

| Parameter | Type | Description |
|-----------|------|-------------|
| `address` | integer | Last-known CAN address (1–255). Updated by discovery. |
| `mac` | text | Product MAC as 12 hex digits (no separators). |
| `deviceType` | integer | DEVICE_ID device type byte. |
| `deviceInstance` | integer | DEVICE_ID device instance (upper 4 bits of byte 6). |
| `logicalId` | text | Stable ID segment (`mac + type + instance` hex). |
| `deviceCapabilities` | integer | Capabilities byte from DEVICE_ID (used by LatchingRelay for position support). |

**Key classes:**
- `MacAddress` — 6-byte MAC, parse/compare/serialize
- `LogicalDeviceId` — MAC + type + instance; `parseThingIdSegment()` parses the UID segment
- `DeviceAddressRegistry` — thread-safe registry, updated from NETWORK + DEVICE_ID messages
- `DeviceConfiguration` — `toLogicalDeviceId()` builds a `LogicalDeviceId` from config
- `BaseIDSMyRVDeviceHandler.resolveDeviceAddress()` — resolves via registry or falls back to `cfg.address`

---

## Key Files to Reference

| Need | File |
|------|------|
| Thing types, channels | `src/main/resources/OH-INF/thing/thing-types.xml` |
| Bridge config (TCP vs SocketCAN) | `BridgeConfiguration.java`, `thing-types.xml` |
| CAN connection interface | `CANConnection.java` (implemented by GatewayClient, SocketCANClient) |
| IDS-CAN message format | `IDSMessage.java`, `docs/reference/MESSAGE_TYPES_GUIDE.md` |
| Session/auth flow | `SessionManager.java`, `docs/reference/SESSION_FLOW_ANALYSIS.md` |
| Constants | `IDSMyRVBindingConstants.java` |
| Stable device identity | `device/LogicalDeviceId.java`, `device/DeviceAddressRegistry.java` |
| Device config | `config/DeviceConfiguration.java` |
| Discovery | `discovery/IDSMyRVDeviceDiscoveryService.java` |

---

## Conventions

- **Null safety:** Use `@NonNullByDefault` on classes; prefer `@Nullable` for nullable params/returns
- **Logging:** SLF4J via `LoggerFactory.getLogger(...)`; use emoji prefixes for INFO-level milestones (🔐 session, ✅ success, 📤 sending, 🔍 discovery)
- **Tests:** JUnit 5, Mockito (subclass mock maker — see `src/test/resources/mockito-extensions/`); run with `mvn clean test`
- **Java:** 21+ only (no older language features); avoid `instanceof` pattern matching for compatibility
- **License header:** See `LICENSE_HEADER.txt` for new files
- **Relay faults:** `LatchingRelayHandler` logs a WARN when a relay reports a fault or doesn't stay on after ON. It must not clear faults or retry ON automatically (possible gas safety lockout)
- **Mockito:** Global mock maker is `mock-maker-subclass` (configured in `src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker`). Use injectable factories instead of `mockConstruction` for classes that create sockets or other resources.

---

## Common Tasks

- **Add a device type:** Update `thing-types.xml` (add config params including optional identity params), add handler extending `BaseIDSMyRVDeviceHandler`, add `DeviceType` enum entry, update `IDSMyRVDeviceDiscoveryService`
- **Change a channel:** Edit `thing-types.xml` and the corresponding handler; update the channel constant in `IDSMyRVBindingConstants.java`
- **Protocol change:** Update `idscan/` or `protocol/`, add/update tests in `src/test/`
- **Build:** `mvn clean package` — JAR in `target/org.openhab.binding.idsmyrv-5.0.2-SNAPSHOT.jar`
- **Deploy to LXC:** `scp target/*.jar user@host:/tmp/ && pct push <id> /tmp/*.jar /usr/share/openhab/addons/`
- **After any change:** Update relevant docs (see Documentation Maintenance Rule above)

---

## Docs Quick Links

- **Setup:** `docs/guides/SETUP_GUIDE.md`
- **Deploy:** `docs/guides/DEPLOYMENT_GUIDE.md`
- **Quick start (users):** `docs/guides/QUICK_START.md`
- **Device identity:** `docs/guides/DEVICE_IDENTITY.md`
- **SocketCAN:** `docs/guides/SOCKETCAN_QUICKSTART.md`
- **Full catalog:** `DOCS_INDEX.md`

---

## Scripts

- `./scripts/setup-and-test.sh` — Install deps (macOS/Linux) + run tests
- `source scripts/set-java21.sh` — Set JAVA_HOME (must be sourced)
- `./scripts/troubleshoot.sh` — Check deployment; set `OPENHAB_ADDONS`, `OPENHAB_LOG`, `OPENHAB_EVENTS_LOG` if needed
