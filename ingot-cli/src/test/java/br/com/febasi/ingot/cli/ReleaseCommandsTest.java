package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.testing.GitFixture;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-51 through the command line: {@code ingot release} and {@code ingot api-diff} reach
 * ingot-build, and in a workspace member's directory act on that member with its tag prefix.
 */
class ReleaseCommandsTest {
    @TempDir
    Path tmp;

    private record Run(int code, String out, String err) {}

    private Run run(Path dir, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Main main = new Main(new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                Map.of("INGOT_HOME", tmp.resolve("home").toString()), dir);
        int code = main.run(args);
        return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void inAMemberDirectoryTheMemberIsReleasedWithItsPrefix() {
        GitFixture mono = GitFixture.create(tmp.resolve("mono"));
        mono.git("config", "user.name", "Ingot Test");
        mono.git("config", "user.email", "test@example.invalid");
        mono.manifest("[package]\nname = \"mono\"\n\n[workspace]\nrepository = \"example.com/acme/mono\"\nmembers = [\"lib\"]\n");
        mono.file("lib/ingot.toml", GitFixture.packageManifest("lib"));
        mono.file("lib/src/main/java/lib/A.java", "package lib;\npublic class A { public void a() {} }\n");
        assertEquals(0, run(mono.directory(), "lock").code(), "a commit is built with the lock it holds");
        mono.commit("lib");
        mono.annotatedTag("lib/v1.0.0");
        mono.file("lib/src/main/java/lib/A.java", "package lib;\npublic class A { }\n");
        mono.commit("drop a");

        Path lib = mono.directory().resolve("lib");
        Run refused = run(lib, "release", "minor");
        assertEquals(1, refused.code(), refused.out());
        assertTrue(refused.err().contains("requires major (lib.A#a())"), refused.err());

        Run dry = run(lib, "release");
        assertEquals(0, dry.code(), dry.err());
        assertTrue(dry.out().contains("next version: lib/v2.0.0 (major)"), dry.out());

        Run diff = run(lib, "api-diff", "1.0.0", "HEAD");
        assertEquals(0, diff.code(), diff.err());
        assertTrue(diff.out().contains("method-removed"), diff.out());
    }
}
