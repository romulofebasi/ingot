package br.com.febasi.ingot.lsp;

import static br.com.febasi.ingot.lsp.Protocol.map;
import static br.com.febasi.ingot.lsp.Protocol.obj;

import br.com.febasi.ingot.source.git.GitRunner;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.Pipe;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * An LSP client for tests: it runs a {@link LanguageServer} on in-memory streams, the same
 * way an editor runs {@code ingot lsp} on stdin and stdout, and exchanges framed JSON-RPC
 * messages with it.
 */
final class LspClient {
    private static final long TIMEOUT_SECONDS = 60;

    private final Transport transport;
    private final Thread server;
    private final Thread reader;
    private final AtomicInteger exitCode = new AtomicInteger(-1);
    private final AtomicInteger ids = new AtomicInteger();
    private final Map<Long, CompletableFuture<Map<String, Object>>> pending = new ConcurrentHashMap<>();
    private final List<Map<String, Object>> notifications = new ArrayList<>();

    LspClient(Path home, GitRunner git) {
        try {
            Pipe toServer = Pipe.open();
            Pipe fromServer = Pipe.open();
            LanguageServer ls = new LanguageServer(Channels.newInputStream(toServer.source()),
                    Channels.newOutputStream(fromServer.sink()), home, git, "test");
            server = Thread.ofPlatform().name("ingot-lsp").start(() -> {
                exitCode.set(ls.run());
                try {
                    fromServer.sink().close();
                } catch (IOException ignored) {
                    // The reader sees the end of the stream either way.
                }
            });
            transport = new Transport(Channels.newInputStream(fromServer.source()), Channels.newOutputStream(toServer.sink()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        reader = Thread.ofPlatform().name("lsp-client").start(this::readLoop);
    }

    private void readLoop() {
        try {
            String body;
            while ((body = transport.read()) != null) {
                Map<String, Object> message = map(JsonReader.parse(body));
                if (message.get("id") instanceof Long id && !message.containsKey("method")) {
                    CompletableFuture<Map<String, Object>> f = pending.remove(id);
                    if (f != null) {
                        f.complete(message);
                    }
                } else {
                    synchronized (notifications) {
                        notifications.add(message);
                        notifications.notifyAll();
                    }
                }
            }
        } catch (IOException e) {
            // The server closed its end.
        }
    }

    /** Sends a request and returns the whole response message ({@code result} or {@code error}). */
    Map<String, Object> response(String method, Object params) {
        long id = ids.incrementAndGet();
        CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
        pending.put(id, f);
        send(obj("jsonrpc", "2.0", "id", id, "method", method, "params", params));
        try {
            return f.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("no response to " + method, e);
        }
    }

    /** Sends a request and returns its result, failing on an error response. */
    Object request(String method, Object params) {
        Map<String, Object> r = response(method, params);
        if (r.containsKey("error")) {
            throw new AssertionError(method + " failed: " + r.get("error"));
        }
        return r.get("result");
    }

    void notify(String method, Object params) {
        send(obj("jsonrpc", "2.0", "method", method, "params", params));
    }

    Map<String, Object> initialize() {
        Map<String, Object> result = map(request("initialize", obj("processId", null, "rootUri", null, "capabilities", obj())));
        notify("initialized", obj());
        return result;
    }

    /** The number of notifications received so far, to wait for one that arrives later. */
    int mark() {
        synchronized (notifications) {
            return notifications.size();
        }
    }

    /** Waits for a notification after {@code from} with {@code method} whose params match. */
    Map<String, Object> await(int from, String method, Predicate<Map<String, Object>> params) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        synchronized (notifications) {
            int i = from;
            while (true) {
                for (; i < notifications.size(); i++) {
                    Map<String, Object> n = notifications.get(i);
                    if (method.equals(n.get("method")) && params.test(map(n.get("params")))) {
                        return map(n.get("params"));
                    }
                }
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new AssertionError("no " + method + " notification; received " + notifications.subList(from, notifications.size()));
                }
                try {
                    notifications.wait(TimeUnit.NANOSECONDS.toMillis(left) + 1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }
        }
    }

    /** Sends shutdown and exit, and returns the server's exit code. */
    int shutdown() {
        request("shutdown", null);
        return exit();
    }

    /** Sends exit and returns the server's exit code. */
    int exit() {
        notify("exit", null);
        try {
            server.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            reader.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return exitCode.get();
    }

    private void send(Map<String, Object> message) {
        try {
            transport.write(message);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
