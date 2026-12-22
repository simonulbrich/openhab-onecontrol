package org.openhab.binding.idsmyrv.internal.handler;

import org.openhab.binding.idsmyrv.internal.IDSMyRVBindingConstants;
import org.openhab.binding.idsmyrv.internal.device.LogicalDeviceId;

import java.util.HexFormat;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.idsmyrv.internal.can.Address;
import org.openhab.binding.idsmyrv.internal.can.CANMessage;
import org.openhab.binding.idsmyrv.internal.config.DeviceConfiguration;
import org.openhab.binding.idsmyrv.internal.idscan.CommandBuilder;
import org.openhab.binding.idsmyrv.internal.idscan.DeviceType;
import org.openhab.binding.idsmyrv.internal.idscan.IDSMessage;
import org.openhab.binding.idsmyrv.internal.idscan.MessageType;
import org.openhab.binding.idsmyrv.internal.idscan.SessionManager;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.thing.Bridge;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingStatusInfo;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.binding.ThingHandler;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link LatchingRelayHandler} handles latching relay devices.
 *
 * @author Simon Ulbrich - Initial contribution
 */
@NonNullByDefault
public class LatchingRelayHandler extends BaseIDSMyRVDeviceHandler {

    private @Nullable DeviceConfiguration config;
    private @Nullable ScheduledFuture<?> commandTimeoutTask;

    private boolean isOn = false;
    private boolean waitingForStatus = false;
    private int lastPosition = -1; // Track last position value for change detection

    /**
     * Timestamp of the last command sent (ms). Used to ignore the device's pre-switch
     * status echo that arrives shortly after a command is sent.
     */
    private volatile long lastCommandSentMs = 0;
    private static final long COMMAND_ECHO_GRACE_MS = 2000;

    private static final HexFormat STATUS_HEX = HexFormat.ofDelimiter(" ").withUpperCase();

    /** True from sending ON until the first status after the grace period shows whether the relay stayed on. */
    private volatile boolean onAwaitingCheck = false;
    /** Whether the relay reported ON at any point since the last ON command. */
    private volatile boolean reportedOnSinceCommand = false;

    // Last reported fault condition, so a change is logged once rather than on every status broadcast
    private boolean lastOutputDisabled = false;
    private int lastDtcReason = 0;

    public LatchingRelayHandler(Thing thing) {
        super(thing);
    }

    @Override
    protected void initializeDevice() {
        logger.debug("Initializing Latching Relay Handler for thing {}", getThing().getUID());

        config = getConfigAs(DeviceConfiguration.class);

        if (!config.isValid()) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.CONFIGURATION_ERROR,
                    "Invalid device address: must be between 1 and 255");
            return;
        }

        // Check bridge status
        Bridge bridge = getBridge();
        if (bridge == null) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_UNINITIALIZED, "No bridge configured");
            return;
        }

        ThingStatusInfo bridgeStatus = bridge.getStatusInfo();
        if (bridgeStatus.getStatus() != ThingStatus.ONLINE) {
            updateStatus(ThingStatus.OFFLINE, ThingStatusDetail.BRIDGE_OFFLINE, "Bridge is not online");
            return;
        }

        updateStatus(ThingStatus.ONLINE);
    }

    @Override
    public Address getDeviceAddress() {
        DeviceConfiguration cfg = config;
        return cfg != null ? resolveDeviceAddress(cfg) : new Address(0);
    }

    /**
     * Get the device type for this relay.
     *
     * Priority order:
     * 1. config.deviceType — set from the "deviceType" config parameter (populated by discovery).
     *    Note: "deviceType" is a config parameter name in thing-types.xml, so OpenHAB stores it
     *    in thing configuration, NOT in thing properties.
     * 2. Thing UID segment — for stable-identity things the UID encodes MAC+type+instance.
     * 3. Legacy: thing properties — for hand-configured things that set deviceType as a property.
     * 4. Default: LATCHING_RELAY (Type 1).
     */
    private DeviceType getDeviceType() {
        // Primary: read from configuration (populated by discovery result or manual config)
        DeviceConfiguration cfg = config;
        if (cfg != null && cfg.deviceType > 0) {
            DeviceType dt = DeviceType.fromValue(cfg.deviceType);
            if (dt != null && dt != DeviceType.UNKNOWN) {
                logger.debug("Device type from config: {} (0x{})", dt.getName(),
                        String.format("%02X", cfg.deviceType));
                return dt;
            }
        }

        // Secondary: parse from Thing UID (stable-identity things encode type in the UID)
        LogicalDeviceId lid = LogicalDeviceId.parseThingIdSegment(getThing().getUID().getId());
        if (lid != null && lid.getDeviceType() > 0) {
            DeviceType dt = DeviceType.fromValue(lid.getDeviceType());
            if (dt != null && dt != DeviceType.UNKNOWN) {
                logger.debug("Device type from Thing UID: {} (0x{})", dt.getName(),
                        String.format("%02X", lid.getDeviceType()));
                return dt;
            }
        }

        // Legacy: thing properties (for things where deviceType was set as a property rather
        // than a config parameter)
        Object deviceTypeValue = getThing().getProperties().get(IDSMyRVBindingConstants.PROPERTY_DEVICE_TYPE);
        if (deviceTypeValue instanceof Integer intVal) {
            DeviceType dt = DeviceType.fromValue(intVal);
            if (dt != null) {
                return dt;
            }
        } else if (deviceTypeValue instanceof String strVal) {
            try {
                DeviceType dt = DeviceType.fromValue(Integer.parseInt(strVal));
                if (dt != null) {
                    return dt;
                }
            } catch (NumberFormatException e) {
                logger.debug("Could not parse device type property: {}", deviceTypeValue);
            }
        }

        logger.debug("No device type found for {}, defaulting to LATCHING_RELAY (Type 1)", getThing().getUID());
        return DeviceType.LATCHING_RELAY;
    }

    /**
     * Check if position is supported based on device capabilities.
     * Position is supported if SupportsCoarsePosition (bit 1 = 0x02) or
     * SupportsFinePosition (bit 2 = 0x04) flags are set in the capabilities byte.
     *
     * Reads from config.deviceCapabilities (the "deviceCapabilities" config parameter,
     * populated by discovery).
     */
    private boolean isPositionSupported() {
        DeviceConfiguration cfg = config;
        int capabilities = -1;

        // Primary: read from configuration
        if (cfg != null && cfg.deviceCapabilities >= 0) {
            capabilities = cfg.deviceCapabilities;
        } else {
            // Legacy: fall back to thing properties for hand-configured things
            Object capabilitiesValue = getThing().getProperties()
                    .get(IDSMyRVBindingConstants.PROPERTY_DEVICE_CAPABILITIES);
            if (capabilitiesValue instanceof Integer intVal) {
                capabilities = intVal;
            } else if (capabilitiesValue instanceof String strVal) {
                try {
                    capabilities = Integer.parseInt(strVal);
                } catch (NumberFormatException e) {
                    return false;
                }
            }
        }

        if (capabilities < 0) {
            return false;
        }

        // Check for SupportsCoarsePosition (0x02) or SupportsFinePosition (0x04)
        boolean supported = (capabilities & 0x02) != 0 || (capabilities & 0x04) != 0;
        logger.debug("Position support check: capabilities=0x{}, supported={}", String.format("%02X", capabilities),
                supported);
        return supported;
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            // Refresh state - we'll update from STATUS messages
            return;
        }

        String channelId = channelUID.getId();

        try {
            if (IDSMyRVBindingConstants.CHANNEL_RELAY_SWITCH.equals(channelId)) {
                if (command instanceof OnOffType onOffCommand) {
                    handleSwitchCommand(onOffCommand);
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to handle command: {}", e.getMessage());
        }
    }

    /**
     * Handle a switch ON/OFF command.
     */
    private void handleSwitchCommand(OnOffType command) throws Exception {
        DeviceConfiguration cfg = config;
        if (cfg == null) {
            return;
        }

        Address targetAddress = resolveDeviceAddress(cfg);
        Bridge bridge = getBridge();
        if (bridge == null) {
            throw new Exception("Bridge not available");
        }
        ThingHandler handler = bridge.getHandler();
        if (!(handler instanceof IDSMyRVBridgeHandler)) {
            throw new Exception("Bridge handler not available");
        }
        IDSMyRVBridgeHandler bridgeHandler = (IDSMyRVBridgeHandler) handler;

        // This command replaces any earlier ON that was still being checked
        onAwaitingCheck = false;
        reportedOnSinceCommand = false;

        // Ensure session is open
        ensureSession(targetAddress, bridgeHandler);

        // Determine device type from thing properties to use correct command format
        DeviceType deviceType = getDeviceType();

        // Build command
        CommandBuilder builder = new CommandBuilder(bridgeHandler.getSourceAddress(), targetAddress);
        CANMessage message;
        if (command == OnOffType.ON) {
            if (deviceType == DeviceType.LATCHING_RELAY_TYPE_2) {
                message = builder.setRelayOnType2();
            } else {
                // Default to Type 1 format (also for LATCHING_RELAY)
                message = builder.setRelayOnType1();
            }
            isOn = true;
            logger.info("🔌 Sending ON command to relay {} (type: {})", cfg.address, deviceType.getName());
        } else {
            if (deviceType == DeviceType.LATCHING_RELAY_TYPE_2) {
                message = builder.setRelayOffType2();
            } else {
                // Default to Type 1 format (also for LATCHING_RELAY)
                message = builder.setRelayOffType1();
            }
            isOn = false;
            logger.info("🔌 Sending OFF command to relay {} (type: {})", cfg.address, deviceType.getName());
        }

        // Update channel state immediately (don't wait for device echo)
        updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_SWITCH, command == OnOffType.ON ? OnOffType.ON : OnOffType.OFF);

        // Send command
        bridgeHandler.sendMessage(message);

        // Record the time AFTER sending so the grace period starts from actual CAN transmission,
        // not from before the updateState() pipeline delay.
        lastCommandSentMs = System.currentTimeMillis();
        waitingForStatus = true;
        onAwaitingCheck = command == OnOffType.ON;

        // Set a timeout for status update
        scheduleCommandTimeout();

        logger.debug("Sent {} command to relay {}", command, cfg.address);
    }

    // ensureSession() is now inherited from BaseIDSMyRVDeviceHandler

    /**
     * Schedule a timeout task for command execution.
     */
    private void scheduleCommandTimeout() {
        ScheduledFuture<?> task = commandTimeoutTask;
        if (task != null) {
            task.cancel(false);
        }

        commandTimeoutTask = scheduler.schedule(() -> {
            if (waitingForStatus) {
                logger.warn("Command timeout - no status update received");
                waitingForStatus = false;
            }
        }, 5, TimeUnit.SECONDS);
    }

    @Override
    public void handleIDSMessage(IDSMessage message) {
        DeviceConfiguration cfg = config;
        if (cfg == null) {
            return;
        }

        // Process session responses (RESPONSE messages from our target device to us)
        SessionManager sm = sessionManager;
        if (sm != null && message.getMessageType() == MessageType.RESPONSE) {
            // Only forward RESPONSEs from our target device
            if (isMessageForDevice(message.getSourceAddress(), cfg)) {
                Bridge bridge = getBridge();
                if (bridge != null) {
                    ThingHandler handler = bridge.getHandler();
                    if (handler instanceof IDSMyRVBridgeHandler bridgeHandler) {
                        if (message.getTargetAddress().equals(bridgeHandler.getSourceAddress())) {
                            logger.debug("🔄 Forwarding RESPONSE to SessionManager: from device {}",
                                    message.getSourceAddress().getValue());
                            sm.processResponse(message);
                        }
                    }
                }
            }
        }

        // Check if this is a status update from our device
        if (message.getMessageType() == MessageType.DEVICE_STATUS
                && isMessageForDevice(message.getSourceAddress(), cfg)) {
            if (waitingForStatus) {
                // Command completed, cancel timeout
                ScheduledFuture<?> task = commandTimeoutTask;
                if (task != null) {
                    task.cancel(false);
                }
                waitingForStatus = false;
            }

            // Ignore the device's pre-switch status echo that arrives shortly after a command.
            // The device broadcasts its current (pre-switch) state before physically switching,
            // so we don't let it change the switch for a short grace period after each command.
            // The fault, position and current channels are still updated.
            long elapsed = System.currentTimeMillis() - lastCommandSentMs;
            boolean inGracePeriod = elapsed < COMMAND_ECHO_GRACE_MS;
            if (inGracePeriod) {
                logger.debug("Ignoring switch state from device {} ({}ms after last command — within {}ms grace period)",
                        cfg.address, elapsed, COMMAND_ECHO_GRACE_MS);
            }

            // Update state from status message
            updateRelayStatus(message.getData(), inGracePeriod);
        }
    }

    /**
     * Update relay status from device status message.
     * Supports both Type 1 (1 byte) and Type 2 (6+ bytes) status formats.
     *
     * @param inGracePeriod true shortly after a command, when the reported switch state may be out of date
     */
    private void updateRelayStatus(byte[] data, boolean inGracePeriod) {
        if (data.length < 1) {
            logger.debug("Relay status message too short");
            return;
        }

        DeviceType deviceType = getDeviceType();
        boolean isType2 = (deviceType == DeviceType.LATCHING_RELAY_TYPE_2) || (data.length >= 6);

        if (isType2 && data.length >= 6) {
            // Type 2 status format (from C# LogicalDeviceRelayStatusType2):
            // Byte 0, bits 0-3 (0x0F): RawOutputState (0=Off, 1=On, other=Unknown)
            // Byte 0, bit 5 (0x20): OutputDisabledLatchBit
            // Byte 1: Position (0-100, or 255 if unknown)
            // Bytes 2-3: CurrentDrawAmps (fixed point 8.8, big-endian, 0xFFFF = not supported)
            // Bytes 4-5: DTC_ID (uint16, big-endian, 0 = UNKNOWN)

            // Parse state: lower 4 bits, 0=Off, 1=On, other=Unknown
            // From C#: State == RelayBasicOutputState.On (which is 1)
            int rawOutputState = data[0] & 0x0F;
            boolean newState = (rawOutputState == 1); // Only 1 means ON
            boolean outputDisabled = (data[0] & 0x20) != 0; // Bit 5
            int position = data[1] & 0xFF;

            // Current draw: fixed point 8.8 format (big-endian)
            // From C#: FixedPointUnsignedBigEndian8X8.ToFloat() = (float)(int)fixedPointNumber / 256f
            int currentRaw = ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
            float currentDrawAmps = currentRaw / 256.0f;
            // Check if current is supported (0xFFFF = not supported)
            boolean currentSupported = (currentRaw != 0xFFFF);

            // DTC reason: uint16 big-endian (0 = UNKNOWN)
            int dtcReason = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
            // From C#: IsFaulted returns true only if OutputDisabled && OutputDisabledDtcReason != DTC_ID.UNKNOWN
            boolean faulted = outputDisabled && (dtcReason != 0);

            // Track position changes for conditional updates
            lastPosition = position; // Update tracked position

            checkRelayCondition(newState, outputDisabled, dtcReason, data, inGracePeriod);

            // Update switch state
            if (!inGracePeriod && newState != isOn) {
                isOn = newState;
                updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_SWITCH, isOn ? OnOffType.ON : OnOffType.OFF);
            }

            // Update fault status (always update to ensure it's set)
            updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_FAULT, faulted ? OnOffType.ON : OnOffType.OFF);

            // Update output disabled status (always update to ensure it's set)
            updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_OUTPUT_DISABLED,
                    outputDisabled ? OnOffType.ON : OnOffType.OFF);

            // Update position only if device supports it
            if (isPositionSupported()) {
                // Update position (always update, even if value hasn't changed)
                // From C#: IsPositionKnown returns true if Position <= 100
                if (position <= 100) {
                    updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_POSITION, new DecimalType(position));
                } else {
                    // Position unknown (255 or > 100), set to 255 to indicate unknown
                    updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_POSITION, new DecimalType(255));
                }
            }

            // Update current draw (always update, but use 0 if not supported)
            if (currentSupported) {
                updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_CURRENT_DRAW, new DecimalType(currentDrawAmps));
            } else {
                // Current not supported, set to 0
                updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_CURRENT_DRAW, new DecimalType(0));
            }

            // Update DTC reason (always update)
            updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_DTC_REASON, new DecimalType(dtcReason));

            DeviceConfiguration cfg = config;
            logger.debug(
                    "Relay {} status updated (Type 2): state={} (raw={}), faulted={}, outputDisabled={}, position={}, current={}A (raw=0x{}), dtc={}",
                    cfg != null ? cfg.address : "?", newState ? "ON" : "OFF", rawOutputState, faulted, outputDisabled,
                    position, currentSupported ? String.format("%.2f", currentDrawAmps) : "N/A",
                    String.format("%04X", currentRaw), dtcReason);
        } else {
            // Type 1 status format (from C# LogicalDeviceRelayBasicStatusType1):
            // Bit 0 (0x01): RelayStateBit (ON/OFF)
            // Bit 6 (0x40): FaultBit (faulted/disabled)
            boolean newState = (data[0] & 0x01) != 0;
            boolean faulted = (data[0] & 0x40) != 0;
            boolean outputDisabled = faulted; // Type 1: OutputDisabled == IsFaulted

            checkRelayCondition(newState, outputDisabled, 0, data, inGracePeriod);

            // Update switch state
            if (!inGracePeriod && newState != isOn) {
                isOn = newState;
                updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_SWITCH, isOn ? OnOffType.ON : OnOffType.OFF);
            }

            // Update fault status
            updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_FAULT, faulted ? OnOffType.ON : OnOffType.OFF);

            // Update output disabled status
            updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_OUTPUT_DISABLED,
                    outputDisabled ? OnOffType.ON : OnOffType.OFF);

            // Type 1 doesn't support position, current, or DTC
            // Position: not supported (255)
            updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_POSITION, new DecimalType(255));

            // Current: not supported (0)
            updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_CURRENT_DRAW, new DecimalType(0));

            // DTC: UNKNOWN (0)
            updateState(IDSMyRVBindingConstants.CHANNEL_RELAY_DTC_REASON, new DecimalType(0));

            DeviceConfiguration cfg = config;
            logger.debug("Relay {} status updated (Type 1): state={}, faulted={}", cfg != null ? cfg.address : "?",
                    newState ? "ON" : "OFF", faulted);
        }
    }

    /**
     * Log why a relay isn't delivering what was asked of it: when it reports a new fault condition, and when an ON
     * command didn't hold. This only reports. A fault can be a safety lockout (e.g. a gas appliance that failed to
     * light), so the binding must not clear it or repeat the ON command by itself.
     */
    private void checkRelayCondition(boolean reportedOn, boolean outputDisabled, int dtcReason, byte[] data,
            boolean inGracePeriod) {
        DeviceConfiguration cfg = config;
        Object address = cfg != null ? cfg.address : "?";

        if (outputDisabled != lastOutputDisabled || dtcReason != lastDtcReason) {
            lastOutputDisabled = outputDisabled;
            lastDtcReason = dtcReason;
            if (outputDisabled || dtcReason != 0) {
                logger.warn("Relay {} reports a fault condition: state={}, outputDisabled={}, dtcReason={}, status=[{}]",
                        address, reportedOn ? "ON" : "OFF", outputDisabled, dtcReason, STATUS_HEX.formatHex(data));
            } else {
                logger.info("Relay {} fault condition cleared: state={}, status=[{}]", address,
                        reportedOn ? "ON" : "OFF", STATUS_HEX.formatHex(data));
            }
        }

        if (reportedOn) {
            reportedOnSinceCommand = true;
        }
        if (onAwaitingCheck && !inGracePeriod) {
            onAwaitingCheck = false;
            if (!reportedOn) {
                logger.warn(
                        "Relay {} did not stay on after ON command: {}, outputDisabled={}, dtcReason={}, status=[{}]",
                        address, reportedOnSinceCommand ? "it reported ON, then OFF" : "it never reported ON",
                        outputDisabled, dtcReason, STATUS_HEX.formatHex(data));
            }
        }
    }

    @Override
    public void dispose() {
        ScheduledFuture<?> task = commandTimeoutTask;
        if (task != null) {
            task.cancel(false);
            commandTimeoutTask = null;
        }

        super.dispose();
    }
}
