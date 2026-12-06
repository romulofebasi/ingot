package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.CountingGit;
import br.com.febasi.ingot.testing.GitFixture;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-82 review: a repository renamed on its host redirects, and git would follow the redirect
 * with the worker's credential to a path outside the export policy. With {@code --policy} the
 * export refuses redirects. A local dumb-HTTP server stands in for the host: {@code acme/money}
 * redirects to {@code renamed/money}.
 */
class PreMergeRedirectTest {
    @TempDir
    Path tmp;

    private HttpServer server;
    private Path worker;
    private CountingGit git;
    private int redirects;

    private record Run(int code, String out, String err) {}

    private Run run(String home, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve(home).toString()), worker, git.runner()).run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static void git(Path dir, String... args) throws Exception {
        List<String> cmd = new java.util.ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), out);
    }

    @BeforeEach
    void host() throws Exception {
        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.packageManifest("money"));
        money.commit("money");
        money.tag("v1.4.0");
        Path served = tmp.resolve("served");
        Path bare = served.resolve("renamed/money");
        Files.createDirectories(bare.getParent());
        git(tmp, "clone", "--bare", "--no-local", "-q", money.directory().toString(), bare.toString());
        git(bare, "update-server-info");

        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> serve(exchange, served));
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/acme/";
        git = CountingGit.create(tmp.resolve("bin"), List.of("url." + base + ".insteadOf=https://git.example.com/acme/"));

        worker = tmp.resolve("worker");
        Files.createDirectories(worker);
        Files.writeString(worker.resolve("ingot.toml"), """
                [package]
                name = "billing"

                [dependencies]
                "example.com/acme/money" = { version = "1.4.0", git = "https://git.example.com/acme/money" }
                """);
        Files.writeString(tmp.resolve("policy.toml"), "[[allow]]\nhost = \"git.example.com\"\nprefix = \"acme/\"\n");
    }

    private void serve(HttpExchange exchange, Path served) throws IOException {
        String path = exchange.getRequestURI().getRawPath();
        String query = exchange.getRequestURI().getRawQuery();
        try (exchange) {
            if (path.startsWith("/acme/")) {
                redirects++;
                exchange.getResponseHeaders().add("Location", "/renamed/" + path.substring("/acme/".length())
                        + (query == null ? "" : "?" + query));
                exchange.sendResponseHeaders(301, -1);
                return;
            }
            // Smart HTTP through git http-backend as a CGI program, as a git host serves it.
            ProcessBuilder pb = new ProcessBuilder("git", "http-backend");
            Map<String, String> env = pb.environment();
            env.put("GIT_PROJECT_ROOT", served.toString());
            env.put("GIT_HTTP_EXPORT_ALL", "1");
            env.put("PATH_INFO", path);
            env.put("QUERY_STRING", query == null ? "" : query);
            env.put("REQUEST_METHOD", exchange.getRequestMethod());
            env.put("REMOTE_ADDR", "127.0.0.1");
            String type = exchange.getRequestHeaders().getFirst("Content-Type");
            env.put("CONTENT_TYPE", type == null ? "" : type);
            String encoding = exchange.getRequestHeaders().getFirst("Content-Encoding");
            if (encoding != null) {
                env.put("HTTP_CONTENT_ENCODING", encoding);
            }
            String protocol = exchange.getRequestHeaders().getFirst("Git-Protocol");
            if (protocol != null) {
                env.put("GIT_PROTOCOL", protocol);
            }
            Process p = pb.start();
            Thread input = Thread.ofVirtual().start(() -> {
                try (OutputStream in = p.getOutputStream()) {
                    exchange.getRequestBody().transferTo(in);
                } catch (IOException ignored) {
                    // http-backend exited; its status says why.
                }
            });
            byte[] cgi = p.getInputStream().readAllBytes();
            try {
                input.join();
                p.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
            int split = indexOf(cgi, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
            int skip = 4;
            if (split < 0) {
                split = indexOf(cgi, "\n\n".getBytes(StandardCharsets.ISO_8859_1));
                skip = 2;
            }
            int status = 200;
            for (String line : new String(cgi, 0, Math.max(split, 0), StandardCharsets.ISO_8859_1).split("\r?\n")) {
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String name = line.substring(0, colon).trim();
                String value = line.substring(colon + 1).trim();
                if (name.equalsIgnoreCase("Status")) {
                    status = Integer.parseInt(value.split(" ")[0]);
                } else {
                    exchange.getResponseHeaders().add(name, value);
                }
            }
            int start = split < 0 ? cgi.length : split + skip;
            int length = cgi.length - start;
            exchange.sendResponseHeaders(status, length == 0 ? -1 : length);
            if (length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(cgi, start, length);
                }
            }
        }
    }

    private static int indexOf(byte[] data, byte[] needle) {
        for (int i = 0; i + needle.length <= data.length; i++) {
            if (java.util.Arrays.equals(data, i, i + needle.length, needle, 0, needle.length)) {
                return i;
            }
        }
        return -1;
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void aPolicyExportRefusesARedirectThatAPlainExportFollows() {
        Run lock = run("lock-home", "lock");
        assertEquals(0, lock.code(), lock.err());
        assertTrue(redirects > 0, "the stand-in host redirected");

        Run plain = run("plain-home", "fetch", "--export", "../plain-bundle");
        assertEquals(0, plain.code(), "without a policy git follows the redirect: " + plain.err());

        redirects = 0;
        Run policy = run("policy-home", "fetch", "--export", "../policy-bundle", "--policy", tmp.resolve("policy.toml").toString());
        assertNotEquals(0, policy.code(), policy.out());
        assertTrue(redirects > 0, "git asked the host, and the host redirected");
        assertTrue(policy.err().contains("redirect"), policy.err());
        assertFalse(Files.exists(tmp.resolve("policy-bundle/ingot.provenance")));
    }
}
