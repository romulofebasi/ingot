package br.com.febasi.ingot.bench.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class LatencyProxyTest {
    /** An echo server that answers one connection and closes. */
    private static ServerSocket echo() throws Exception {
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            try (Socket s = server.accept()) {
                s.getInputStream().transferTo(s.getOutputStream());
            } catch (Exception ignored) {
                // The test failed elsewhere.
            }
        });
        return server;
    }

    private static long roundTrip(LatencyProxy proxy, byte[] payload) throws Exception {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), proxy.port())) {
            long start = System.nanoTime();
            OutputStream out = s.getOutputStream();
            out.write(payload);
            out.flush();
            s.shutdownOutput();
            InputStream in = s.getInputStream();
            byte[] back = in.readAllBytes();
            long elapsed = System.nanoTime() - start;
            assertArrayEquals(payload, back);
            return elapsed;
        }
    }

    @Test
    void addsTheRoundTripAndCountsBothDirections() throws Exception {
        byte[] payload = new byte[100_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) i;
        }
        try (ServerSocket server = echo();
                LatencyProxy proxy = new LatencyProxy((InetSocketAddress) server.getLocalSocketAddress(), Duration.ofMillis(120))) {
            long elapsed = roundTrip(proxy, payload);
            assertTrue(elapsed >= Duration.ofMillis(120).toNanos(), "round trip took only " + elapsed / 1_000_000 + " ms");
            assertEquals(2L * payload.length, proxy.bytes());
            assertEquals(payload.length, proxy.bytesToServer());
            assertEquals(1, proxy.connections());

            proxy.reset();
            assertEquals(0, proxy.bytes());
        }
    }

    @Test
    void withoutLatencyItOnlyForwards() throws Exception {
        try (ServerSocket server = echo();
                LatencyProxy proxy = new LatencyProxy((InetSocketAddress) server.getLocalSocketAddress(), Duration.ZERO)) {
            roundTrip(proxy, "hello".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertEquals(10, proxy.bytes());
        }
    }
}
