package br.com.febasi.ingot.prebuilt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ING-19 (ADR-0027 rule 6): release assets are downloaded with GitHub's URL layout from a local
 * server, anonymously, following redirects only where it is safe.
 */
class GitHubReleasesTest {
    private HttpServer server;
    private final Map<String, byte[]> files = new ConcurrentHashMap<>();
    private final Map<String, String> redirects = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> authorization = new CopyOnWriteArrayList<>();
    private GitHubReleases releases;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
        releases = new GitHubReleases(base(), Duration.ofSeconds(10));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private URI base() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void handle(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getRawPath();
        requests.add(path);
        x.getRequestHeaders().getOrDefault("Authorization", List.of()).forEach(authorization::add);
        String to = redirects.get(path);
        byte[] body = files.get(path);
        if (to != null) {
            x.getResponseHeaders().add("Location", to);
            x.sendResponseHeaders(302, -1);
        } else if (body != null) {
            x.sendResponseHeaders(200, body.length);
            try (OutputStream out = x.getResponseBody()) {
                out.write(body);
            }
        } else {
            x.sendResponseHeaders(404, -1);
        }
        x.close();
    }

    @Test
    void anAssetIsDownloadedFromTheReleaseOfItsTag() {
        byte[] jar = "jar bytes".getBytes(StandardCharsets.UTF_8);
        files.put("/acme/money/releases/download/v1.0.0/money-1.0.0-ingot.jar", jar);

        Optional<byte[]> got = releases.fetch("https://github.com/acme/money.git", "v1.0.0", "money-1.0.0-ingot.jar", 1024);

        assertArrayEquals(jar, got.orElseThrow());
        assertEquals(List.of(), authorization, "no credential is ever sent");
    }

    @Test
    void aMissingAssetIsAbsent() {
        assertTrue(releases.fetch("https://github.com/acme/money", "v1.0.0", "money-1.0.0-ingot.jar", 1024).isEmpty());
    }

    @Test
    void aSourceThatIsNotOnGitHubIsNeverAsked() {
        assertTrue(releases.fetch("https://gitlab.com/acme/money.git", "v1.0.0", "money-1.0.0-ingot.jar", 1024).isEmpty());
        assertTrue(releases.fetch("https://token@github.com/acme/money.git", "v1.0.0", "money-1.0.0-ingot.jar", 1024).isEmpty());
        assertTrue(releases.fetch("https://github.com/acme/money/extra", "v1.0.0", "money-1.0.0-ingot.jar", 1024).isEmpty());
        assertEquals(List.of(), requests);
    }

    @Test
    void aTagOfASubdirectoryPackageKeepsItsSlashAndOtherCharactersAreEncoded() {
        files.put("/acme/mono/releases/download/lib/v1.0.0-rc.1%2Bb2/lib-1.0.0-rc.1+b2-ingot.jar", new byte[] {1});

        assertTrue(releases.fetch("https://github.com/acme/mono", "lib/v1.0.0-rc.1+b2", "lib-1.0.0-rc.1+b2-ingot.jar", 1024).isPresent());
    }

    @Test
    void anAssetLargerThanTheLimitIsNotUsed() {
        files.put("/acme/money/releases/download/v1.0.0/money-1.0.0-ingot.jar", new byte[2048]);

        assertTrue(releases.fetch("https://github.com/acme/money", "v1.0.0", "money-1.0.0-ingot.jar", 1024).isEmpty());
    }

    @Test
    void redirectsAreFollowedOnTheSameOriginAndRefusedToPlainHttpElsewhere() {
        files.put("/storage/money.jar", new byte[] {7});
        redirects.put("/acme/money/releases/download/v1.0.0/money-1.0.0-ingot.jar", base() + "/storage/money.jar");
        assertArrayEquals(new byte[] {7},
                releases.fetch("https://github.com/acme/money", "v1.0.0", "money-1.0.0-ingot.jar", 1024).orElseThrow());

        redirects.put("/acme/money/releases/download/v1.0.1/money-1.0.1-ingot.jar", "http://example.invalid/money.jar");
        IngotException e = assertThrows(IngotException.class,
                () -> releases.fetch("https://github.com/acme/money", "v1.0.1", "money-1.0.1-ingot.jar", 1024));
        assertTrue(e.getMessage().contains("not https"), e.getMessage());
    }

    @Test
    void aRedirectLoopStops() {
        redirects.put("/acme/money/releases/download/v1.0.0/money-1.0.0-ingot.jar",
                "/acme/money/releases/download/v1.0.0/money-1.0.0-ingot.jar");
        assertThrows(IngotException.class, () -> releases.fetch("https://github.com/acme/money", "v1.0.0", "money-1.0.0-ingot.jar", 1024));
        assertEquals(GitHubReleases.MAX_REDIRECTS + 1, requests.size());
    }

    @Test
    void anAssetNameCannotLeaveTheRelease() {
        assertThrows(IllegalArgumentException.class, () -> releases.fetch("https://github.com/acme/money", "v1.0.0", "../x.jar", 1024));
        assertThrows(IllegalArgumentException.class, () -> releases.fetch("https://github.com/acme/money", "../v1", "x.jar", 1024));
    }
}
