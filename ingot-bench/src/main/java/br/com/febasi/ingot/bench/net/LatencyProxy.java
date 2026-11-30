package br.com.febasi.ingot.bench.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A loopback TCP proxy that adds a fixed round-trip latency and counts the bytes it carries.
 *
 * <p>Every chunk read from one side is delivered to the other side half the round trip
 * later, in order. Chunks are queued, not serialized behind each other, so the delay adds
 * latency without capping throughput, as a long network path does. Bandwidth itself is not
 * limited.
 */
public final class LatencyProxy implements AutoCloseable {
    private record Chunk(byte[] data, long due) {}

    private static final Chunk EOF = new Chunk(new byte[0], 0);

    private final ServerSocket server;
    private final InetSocketAddress target;
    private final long oneWayNanos;
    private final AtomicLong toServer = new AtomicLong();
    private final AtomicLong toClient = new AtomicLong();
    private final AtomicLong connections = new AtomicLong();
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    /** Listens on a free loopback port and forwards every connection to {@code target}. */
    public LatencyProxy(InetSocketAddress target, Duration roundTrip) throws IOException {
        if (roundTrip.isNegative()) {
            throw new IllegalArgumentException("latency cannot be negative: " + roundTrip);
        }
        this.target = target;
        this.oneWayNanos = roundTrip.toNanos() / 2;
        this.server = new ServerSocket(0, 128, InetAddress.getLoopbackAddress());
        Thread.ofPlatform().daemon().name("latency-proxy-" + server.getLocalPort()).start(this::accept);
    }

    public int port() {
        return server.getLocalPort();
    }

    /** Bytes delivered in both directions since the last {@link #reset}. */
    public long bytes() {
        return toServer.get() + toClient.get();
    }

    public long bytesToServer() {
        return toServer.get();
    }

    public long bytesToClient() {
        return toClient.get();
    }

    /** Connections accepted since the last {@link #reset}. */
    public long connections() {
        return connections.get();
    }

    public void reset() {
        toServer.set(0);
        toClient.set(0);
        connections.set(0);
    }

    private void accept() {
        while (!closed) {
            try {
                Socket client = server.accept();
                connections.incrementAndGet();
                Thread.ofVirtual().start(() -> handle(client));
            } catch (IOException e) {
                if (!closed) {
                    System.err.println("latency proxy: " + e.getMessage());
                }
            }
        }
    }

    private void handle(Socket client) {
        Socket upstream = new Socket();
        open.add(client);
        open.add(upstream);
        try {
            upstream.connect(target);
            client.setTcpNoDelay(true);
            upstream.setTcpNoDelay(true);
            Thread up = pump(client, upstream, toServer);
            Thread down = pump(upstream, client, toClient);
            up.join();
            down.join();
        } catch (IOException e) {
            // The upstream refused the connection; closing the client reports it to git.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            closeQuietly(client);
            closeQuietly(upstream);
            open.remove(client);
            open.remove(upstream);
        }
    }

    /** Copies {@code from} to {@code to} with the one-way delay; returns the writer thread. */
    private Thread pump(Socket from, Socket to, AtomicLong counter) {
        BlockingQueue<Chunk> queue = new LinkedBlockingQueue<>();
        Thread.ofVirtual().start(() -> {
            byte[] buffer = new byte[64 * 1024];
            try {
                InputStream in = from.getInputStream();
                int n;
                while ((n = in.read(buffer)) >= 0) {
                    queue.add(new Chunk(Arrays.copyOf(buffer, n), System.nanoTime() + oneWayNanos));
                }
            } catch (IOException e) {
                // The socket was closed or reset; end this direction.
            }
            queue.add(EOF);
        });
        return Thread.ofVirtual().start(() -> {
            try {
                OutputStream out = to.getOutputStream();
                while (true) {
                    Chunk c = queue.take();
                    if (c == EOF) {
                        to.shutdownOutput();
                        return;
                    }
                    long wait = c.due() - System.nanoTime();
                    if (wait > 0) {
                        Thread.sleep(Duration.ofNanos(wait));
                    }
                    out.write(c.data());
                    out.flush();
                    counter.addAndGet(c.data().length);
                }
            } catch (IOException e) {
                // The peer went away; close both sides so the reader stops too.
                closeQuietly(from);
                closeQuietly(to);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    @Override
    public void close() {
        closed = true;
        closeQuietly(server);
        open.forEach(LatencyProxy::closeQuietly);
    }

    private static void closeQuietly(AutoCloseable c) {
        try {
            c.close();
        } catch (Exception ignored) {
            // Already closed.
        }
    }
}
