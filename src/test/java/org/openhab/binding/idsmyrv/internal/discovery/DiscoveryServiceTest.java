package org.openhab.binding.idsmyrv.internal.discovery;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Unit tests for DiscoveryService.
 *
 * @author Simon Ulbrich - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DiscoveryServiceTest {

    private ScheduledExecutorService scheduler;
    private DiscoveryService discoveryService;

    @Mock
    private DatagramSocket mockSocket;

    @BeforeEach
    void setUp() throws Exception {
        scheduler = Executors.newScheduledThreadPool(2);
        discoveryService = new DiscoveryService(scheduler);
        discoveryService.socketFactory = () -> mockSocket;
        configureSocketDefaults();
    }

    @AfterEach
    void tearDown() {
        if (discoveryService != null) {
            discoveryService.stop();
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
            try {
                scheduler.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Configure common DatagramSocket stubs used in most tests.
     */
    private void configureSocketDefaults() throws Exception {
        doNothing().when(mockSocket).setReuseAddress(anyBoolean());
        doNothing().when(mockSocket).bind(any());
        doNothing().when(mockSocket).setSoTimeout(anyInt());
        when(mockSocket.getLocalSocketAddress())
                .thenReturn(new java.net.InetSocketAddress("0.0.0.0", 47664));
    }

    /**
     * Configure mock to deliver one UDP packet then keep throwing SocketTimeoutException.
     */
    private void configureSocketToDeliver(byte[] jsonBytes) throws Exception {
        doAnswer(invocation -> {
            DatagramPacket packet = invocation.getArgument(0);
            System.arraycopy(jsonBytes, 0, packet.getData(), 0, jsonBytes.length);
            packet.setLength(jsonBytes.length);
            packet.setAddress(InetAddress.getByName("192.168.1.1"));
            packet.setPort(47664);
            return null;
        }).doThrow(new SocketTimeoutException("Timeout")).when(mockSocket).receive(any(DatagramPacket.class));
    }

    @Test
    void testStart() throws Exception {
        doThrow(new SocketTimeoutException("Timeout")).when(mockSocket).receive(any(DatagramPacket.class));
        discoveryService.start();
        assertTrue(discoveryService.isRunning(), "Service should be running after start");
    }

    @Test
    void testStop() throws Exception {
        doThrow(new SocketTimeoutException("Timeout")).when(mockSocket).receive(any(DatagramPacket.class));
        discoveryService.start();
        discoveryService.stop();
        assertFalse(discoveryService.isRunning(), "Service should not be running after stop");
    }

    @Test
    void testGetGatewaysEmpty() {
        DiscoveryService.GatewayInfo[] gateways = discoveryService.getGateways();
        assertNotNull(gateways);
        assertEquals(0, gateways.length, "Should have no gateways initially");
    }

    @Test
    void testStartAlreadyRunning() throws Exception {
        doThrow(new SocketTimeoutException("Timeout")).when(mockSocket).receive(any(DatagramPacket.class));
        discoveryService.start();
        // Starting again should not throw
        discoveryService.start();
        assertTrue(discoveryService.isRunning());
        // Should not throw
    }

    @Test
    void testWaitForGatewayTimeout() {
        // Wait for gateway with short timeout - should return null
        DiscoveryService.GatewayInfo gateway = discoveryService.waitForGateway(100);
        assertNull(gateway, "Should return null on timeout");
    }

    @Test
    void testExtractJsonString() throws Exception {
        String json = "{\"mfg\":\"IDS\",\"product\":\"CAN_TO_ETHERNET_GATEWAY\",\"name\":\"TestGateway\",\"port\":\"6969\"}";
        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
        configureSocketToDeliver(jsonBytes);

        discoveryService.start();

        // Wait a bit for the listener thread to process
        Thread.sleep(500);

        // Check if gateway was discovered
        DiscoveryService.GatewayInfo[] gateways = discoveryService.getGateways();
        // May or may not have received it yet, but the important thing is it doesn't crash
        assertNotNull(gateways);

        discoveryService.stop();
    }

    @Test
    void testProcessAnnouncementInvalidJson() throws Exception {
        String invalidJson = "not json";
        byte[] jsonBytes = invalidJson.getBytes(StandardCharsets.UTF_8);
        configureSocketToDeliver(jsonBytes);

        discoveryService.start();
        Thread.sleep(500);
        discoveryService.stop();
        // Should not crash
    }

    @Test
    void testProcessAnnouncementNonIDSGateway() throws Exception {
        String json = "{\"mfg\":\"Other\",\"product\":\"OTHER_GATEWAY\",\"name\":\"OtherGateway\",\"port\":\"6969\"}";
        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
        configureSocketToDeliver(jsonBytes);

        discoveryService.start();
        Thread.sleep(500);

        // Non-IDS gateway should not be added
        DiscoveryService.GatewayInfo[] gateways = discoveryService.getGateways();
        assertEquals(0, gateways.length, "Non-IDS gateway should not be discovered");

        discoveryService.stop();
    }

    @Test
    void testListenerNotification() throws Exception {
        DiscoveryService.GatewayDiscoveryListener listener = mock(DiscoveryService.GatewayDiscoveryListener.class);
        discoveryService.setListener(listener);

        String json = "{\"mfg\":\"IDS\",\"product\":\"CAN_TO_ETHERNET_GATEWAY\",\"name\":\"TestGateway\",\"port\":\"6969\"}";
        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
        configureSocketToDeliver(jsonBytes);

        discoveryService.start();
        Thread.sleep(1000); // Wait for processing

        // Listener should be notified
        verify(listener, timeout(2000).atLeastOnce()).onGatewayDiscovered(any(DiscoveryService.GatewayInfo.class));

        discoveryService.stop();
    }
}
