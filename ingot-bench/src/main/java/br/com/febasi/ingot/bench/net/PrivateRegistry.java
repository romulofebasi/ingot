package br.com.febasi.ingot.bench.net;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A private package host on the loopback, standing in for GitHub Packages and a private git
 * host in the comparison suite (ING-25, docs/benchmarks.md#comparison-with-maven-and-gradle).
 *
 * <ul>
 *   <li>{@code /maven/...}: a Maven repository in the {@code maven2} layout. {@code GET} and
 *       {@code HEAD} serve files, {@code PUT} stores them (what {@code mvn deploy} and
 *       Gradle's {@code publish} send).
 *   <li>{@code /git/...}: git's smart HTTP protocol, served by {@code git http-backend} as a
 *       CGI program, clone, fetch and push.
 * </ul>
 *
 * <p>Every request needs the token, as HTTP Basic (any user name, the token as password, as
 * GitHub accepts a personal access token) or as a Bearer token. Without it the answer is
 * {@code 401} with a Basic challenge, so clients pay the same extra round trip as against a
 * real host. There is no TLS; put a {@link LatencyProxy} in front to add round trips.
 *
 * <p>Like {@link GitDaemon}, this starts git without {@code GitRunner}: the CGI program needs
 * its own environment and a streamed request body. No credential is passed to git.
 */
public final class PrivateRegistry implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService executor;
    private final Path maven;
    private final Path git;
    private final byte[] token;
    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong unauthorized = new AtomicLong();

    private PrivateRegistry(HttpServer server, ExecutorService executor, Path maven, Path git, String token) {
        this.server = server;
        this.executor = executor;
        this.maven = maven.toAbsolutePath().normalize();
        this.git = git.toAbsolutePath().normalize();
        this.token = token.getBytes(StandardCharsets.UTF_8);
    }

    /** Serves {@code maven} under {@code /maven/} and the bare repositories under {@code git} under {@code /git/}. */
    public static PrivateRegistry start(Path maven, Path git, String token) throws IOException {
        if (token.isBlank()) {
            throw new IllegalArgumentException("the token cannot be blank");
        }
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 128);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        PrivateRegistry registry = new PrivateRegistry(server, executor, maven, git, token);
        server.createContext("/", registry::handle);
        server.setExecutor(executor);
        server.start();
        return registry;
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public InetSocketAddress address() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port());
    }

    /** Requests answered since the last {@link #reset}, refused ones included. */
    public long requests() {
        return requests.get();
    }

    /** Requests refused with {@code 401} since the last {@link #reset}. */
    public long unauthorized() {
        return unauthorized.get();
    }

    public void reset() {
        requests.set(0);
        unauthorized.set(0);
    }

    private void handle(HttpExchange ex) throws IOException {
        requests.incrementAndGet();
        try (ex) {
            if (!authorized(ex.getRequestHeaders().getFirst("Authorization"))) {
                unauthorized.incrementAndGet();
                ex.getResponseHeaders().set("WWW-Authenticate", "Basic realm=\"ingot-bench\"");
                send(ex, 401, "credentials required\n");
                return;
            }
            String path = ex.getRequestURI().getPath();
            if (path.startsWith("/maven/")) {
                maven(ex, path.substring("/maven/".length()));
            } else if (path.startsWith("/git/")) {
                git(ex, path.substring("/git".length()));
            } else {
                send(ex, 404, "not found\n");
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("private registry: " + ex.getRequestMethod() + " " + ex.getRequestURI() + ": " + e);
        }
    }

    private boolean authorized(String header) {
        if (header == null) {
            return false;
        }
        byte[] presented;
        if (header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            presented = header.substring(7).strip().getBytes(StandardCharsets.UTF_8);
        } else if (header.regionMatches(true, 0, "Basic ", 0, 6)) {
            String decoded;
            try {
                decoded = new String(Base64.getDecoder().decode(header.substring(6).strip()), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return false;
            }
            int colon = decoded.indexOf(':');
            presented = (colon < 0 ? "" : decoded.substring(colon + 1)).getBytes(StandardCharsets.UTF_8);
        } else {
            return false;
        }
        return MessageDigest.isEqual(token, presented);
    }

    /** {@code relative} under {@code root}, or {@code null} when it escapes it. */
    private static Path inside(Path root, String relative) {
        Path p = root.resolve(relative).normalize();
        return p.startsWith(root) && !p.equals(root) ? p : null;
    }

    private void maven(HttpExchange ex, String relative) throws IOException {
        Path file = inside(maven, relative);
        String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
        if (file == null) {
            send(ex, 400, "bad path\n");
            return;
        }
        switch (method) {
            case "GET", "HEAD" -> {
                if (!Files.isRegularFile(file)) {
                    send(ex, 404, "not found\n");
                    return;
                }
                long size = Files.size(file);
                if (method.equals("HEAD")) {
                    ex.getResponseHeaders().set("Content-Length", Long.toString(size));
                    ex.sendResponseHeaders(200, -1);
                    return;
                }
                ex.sendResponseHeaders(200, size == 0 ? -1 : size);
                try (OutputStream out = ex.getResponseBody()) {
                    Files.copy(file, out);
                }
            }
            case "PUT" -> {
                Files.createDirectories(file.getParent());
                Path part = file.resolveSibling(file.getFileName() + ".part");
                try (InputStream in = ex.getRequestBody()) {
                    Files.copy(in, part, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                ex.sendResponseHeaders(201, -1);
            }
            default -> send(ex, 405, "method not allowed\n");
        }
    }

    /** Runs {@code git http-backend} for one request (RFC 3875 CGI) and relays its answer. */
    private void git(HttpExchange ex, String pathInfo) throws IOException {
        if (inside(git, pathInfo.substring(1)) == null) {
            send(ex, 400, "bad path\n");
            return;
        }
        ProcessBuilder pb = new ProcessBuilder(List.of("git", "http-backend"));
        Map<String, String> env = pb.environment();
        Headers h = ex.getRequestHeaders();
        env.put("GIT_PROJECT_ROOT", git.toString());
        env.put("GIT_HTTP_EXPORT_ALL", "1");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("REQUEST_METHOD", ex.getRequestMethod());
        env.put("PATH_INFO", pathInfo);
        env.put("QUERY_STRING", ex.getRequestURI().getRawQuery() == null ? "" : ex.getRequestURI().getRawQuery());
        env.put("REMOTE_USER", "bench");
        env.put("REMOTE_ADDR", ex.getRemoteAddress().getAddress().getHostAddress());
        putIfPresent(env, "CONTENT_TYPE", h.getFirst("Content-Type"));
        putIfPresent(env, "CONTENT_LENGTH", h.getFirst("Content-Length"));
        putIfPresent(env, "HTTP_CONTENT_ENCODING", h.getFirst("Content-Encoding"));
        putIfPresent(env, "GIT_PROTOCOL", h.getFirst("Git-Protocol"));
        Process p = pb.start();
        Thread feeder = Thread.ofVirtual().start(() -> {
            try (InputStream in = ex.getRequestBody(); OutputStream out = p.getOutputStream()) {
                in.transferTo(out);
            } catch (IOException e) {
                // git stopped reading; its answer says why.
            }
        });
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        Thread errReader = Thread.ofVirtual().start(() -> {
            try (InputStream err = p.getErrorStream()) {
                err.transferTo(errors);
            } catch (IOException e) {
                // Nothing more to read.
            }
        });
        try (InputStream out = p.getInputStream()) {
            int status = 200;
            String line;
            while (!(line = headerLine(out)).isEmpty()) {
                int colon = line.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                String name = line.substring(0, colon).strip();
                String value = line.substring(colon + 1).strip();
                if (name.equalsIgnoreCase("Status")) {
                    status = Integer.parseInt(value.split(" ", 2)[0]);
                } else {
                    ex.getResponseHeaders().add(name, value);
                }
            }
            ex.sendResponseHeaders(status, 0);
            try (OutputStream body = ex.getResponseBody()) {
                out.transferTo(body);
            }
        } finally {
            try {
                feeder.join();
                errReader.join();
                if (p.waitFor() != 0) {
                    System.err.println("private registry: git http-backend " + pathInfo + ": "
                            + errors.toString(StandardCharsets.UTF_8).strip());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroy();
            }
        }
    }

    private static void putIfPresent(Map<String, String> env, String name, String value) {
        if (value != null) {
            env.put(name, value);
        }
    }

    /** One CGI header line without its line end; empty at the end of the headers or the stream. */
    private static String headerLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0 && b != '\n') {
            if (b != '\r') {
                line.write(b);
            }
        }
        return line.toString(StandardCharsets.ISO_8859_1);
    }

    private static void send(HttpExchange ex, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        if (ex.getRequestMethod().equalsIgnoreCase("HEAD")) {
            ex.sendResponseHeaders(status, -1);
            return;
        }
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
