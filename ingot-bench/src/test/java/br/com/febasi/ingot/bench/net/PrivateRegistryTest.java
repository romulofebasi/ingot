package br.com.febasi.ingot.bench.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PrivateRegistryTest {
    private static final String TOKEN = "bench-token-1";

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static HttpResponse<byte[]> get(PrivateRegistry registry, String path, String authorization) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + registry.port() + path));
        if (authorization != null) {
            b.header("Authorization", authorization);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        }
    }

    @Test
    void servesAnArtifactOnlyWithTheToken(@TempDir Path tmp) throws Exception {
        Path maven = tmp.resolve("maven");
        Path jar = maven.resolve("com/example/lib-a/1.0.0/lib-a-1.0.0.jar");
        Files.createDirectories(jar.getParent());
        byte[] content = {1, 2, 3, 4};
        Files.write(jar, content);
        try (PrivateRegistry registry = PrivateRegistry.start(maven, tmp.resolve("git"), TOKEN)) {
            String path = "/maven/com/example/lib-a/1.0.0/lib-a-1.0.0.jar";

            HttpResponse<byte[]> anonymous = get(registry, path, null);
            assertEquals(401, anonymous.statusCode());
            assertTrue(anonymous.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Basic"));
            assertEquals(401, get(registry, path, basic("bench", "wrong")).statusCode());

            HttpResponse<byte[]> basic = get(registry, path, basic("anyone", TOKEN));
            assertEquals(200, basic.statusCode());
            assertArrayEquals(content, basic.body());
            assertEquals(200, get(registry, path, "Bearer " + TOKEN).statusCode());

            assertEquals(404, get(registry, "/maven/com/example/missing/1.0/missing-1.0.pom", "Bearer " + TOKEN).statusCode());
            assertEquals(5, registry.requests());
            assertEquals(2, registry.unauthorized());
        }
    }

    @Test
    void storesWhatAnAuthorizedClientPutsAndRefusesEscapes(@TempDir Path tmp) throws Exception {
        Path maven = tmp.resolve("maven");
        Files.createDirectories(maven);
        try (PrivateRegistry registry = PrivateRegistry.start(maven, tmp.resolve("git"), TOKEN);
                HttpClient client = HttpClient.newHttpClient()) {
            URI uri = URI.create("http://127.0.0.1:" + registry.port() + "/maven/com/example/lib-r/1.0.0/lib-r-1.0.0.pom");
            byte[] pom = "<project/>".getBytes(StandardCharsets.UTF_8);
            HttpResponse<Void> refused = client.send(HttpRequest.newBuilder(uri).PUT(HttpRequest.BodyPublishers.ofByteArray(pom)).build(),
                    HttpResponse.BodyHandlers.discarding());
            assertEquals(401, refused.statusCode());
            assertTrue(Files.notExists(maven.resolve("com/example/lib-r/1.0.0/lib-r-1.0.0.pom")));

            HttpResponse<Void> stored = client.send(HttpRequest.newBuilder(uri).header("Authorization", basic("bench", TOKEN))
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(pom)).build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(201, stored.statusCode());
            assertArrayEquals(pom, Files.readAllBytes(maven.resolve("com/example/lib-r/1.0.0/lib-r-1.0.0.pom")));

            assertNotEquals(200, get(registry, "/maven/../outside.txt", "Bearer " + TOKEN).statusCode());
        }
    }

    @Test
    void servesGitOverHttpOnlyWithACredential(@TempDir Path tmp) throws Exception {
        Path gitRoot = tmp.resolve("git");
        GitFixture lib = GitFixture.create(tmp.resolve("work/lib-a")).file("README", "lib-a\n");
        lib.commit("first");
        lib.tag("v1.0.0");
        Files.createDirectories(gitRoot.resolve("acme"));
        lib.git("clone", "--quiet", "--bare", lib.directory().toString(), gitRoot.resolve("acme/lib-a.git").toString());

        try (PrivateRegistry registry = PrivateRegistry.start(tmp.resolve("maven"), gitRoot, TOKEN)) {
            String url = "http://127.0.0.1:" + registry.port() + "/git/acme/lib-a.git";
            Path empty = Files.writeString(tmp.resolve("empty.gitconfig"), "");
            assertNotEquals(0, git(empty, tmp, "ls-remote", "--tags", url).exitCode);

            Path store = Files.writeString(tmp.resolve("credentials"), "http://bench:" + TOKEN + "@127.0.0.1:" + registry.port() + "\n");
            Path config = Files.writeString(tmp.resolve("with-credentials.gitconfig"),
                    "[credential]\n\thelper = store --file=" + store + "\n");
            Run listed = git(config, tmp, "ls-remote", "--tags", url);
            assertEquals(0, listed.exitCode, listed.output);
            assertTrue(listed.output.contains("refs/tags/v1.0.0"), listed.output);

            Run cloned = git(config, tmp, "clone", "--quiet", url, tmp.resolve("clone").toString());
            assertEquals(0, cloned.exitCode, cloned.output);
            assertEquals("lib-a\n", Files.readString(tmp.resolve("clone/README")));
        }
    }

    private record Run(int exitCode, String output) {}

    /** Runs git with a given global config; the credential stays in that file, never in the arguments. */
    private static Run git(Path globalConfig, Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("GIT_CONFIG_GLOBAL", globalConfig.toString());
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_TERMINAL_PROMPT", "0");
        env.put("GIT_ASKPASS", "");
        env.remove("SSH_ASKPASS");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(p.waitFor(), out);
    }
}
