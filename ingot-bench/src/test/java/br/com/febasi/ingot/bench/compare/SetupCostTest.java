package br.com.febasi.ingot.bench.compare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SetupCostTest {
    private static final String TOKEN = "secret-123";

    private static void script(Path dir, String name, String text) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name), text, StandardCharsets.UTF_8);
    }

    private static Map<String, String> env(Path sandbox) {
        return Map.of("HOME", sandbox.resolve("home").toString(), "PROJECT", sandbox.resolve("project").toString(), "TOKEN", TOKEN);
    }

    @Test
    void countsWhatEachScriptedStepChanges(@TempDir Path tmp) throws Exception {
        Path task = tmp.resolve("steps/tool/first-dependency");
        script(task, "base.sh", "mkdir -p \"$PROJECT\" \"$HOME\"\nprintf 'one\\ntwo\\n' > \"$PROJECT/build.txt\"\n");
        script(task, "01-config.sh", """
                # step: Add the repository
                # kind: edit
                printf 'repo = x\\n\\nkey = y\\n' > config.txt
                mkdir -p build && printf 'output\\n' > build/ignored.txt
                """);
        script(task, "02-change.sh", """
                # step: Change one line
                # kind: command
                printf 'one\\nTWO\\nthree\\n' > build.txt
                """);
        script(task, "03-token.sh", """
                # step: Create a token
                # kind: manual
                # secret: personal access token with read:packages
                :
                """);
        script(task, "04-store.sh", """
                # step: Store the token
                # kind: edit
                printf 'password=%s\\n' "$TOKEN" > "$HOME/creds.properties"
                """);
        script(task, "verify.sh", "test -f config.txt\n");

        SetupCost.Task result = SetupCost.runTask("tool", task, tmp.resolve("sandbox"), env(tmp.resolve("sandbox")), TOKEN);

        assertTrue(result.verified(), result.verifyOutput());
        List<SetupCost.Step> steps = result.steps();
        assertEquals(4, steps.size());

        SetupCost.Step config = steps.get(0);
        assertEquals("Add the repository", config.name());
        assertEquals("edit", config.kind());
        assertEquals(1, config.filesCreated());
        assertEquals(0, config.filesModified());
        assertEquals(2, config.linesAdded(), "blank lines and the build directory are not counted");
        assertEquals(List.of("config.txt"), config.files());

        SetupCost.Step change = steps.get(1);
        assertEquals("command", change.kind());
        assertEquals(0, change.filesCreated());
        assertEquals(1, change.filesModified());
        assertEquals(2, change.linesAdded());
        assertEquals(1, change.linesRemoved());

        SetupCost.Step manual = steps.get(2);
        assertEquals("manual", manual.kind());
        assertEquals("personal access token with read:packages", manual.secret());
        assertEquals(0, manual.filesCreated() + manual.filesModified());

        SetupCost.Step store = steps.get(3);
        assertNull(store.secret());
        assertEquals(List.of("~/creds.properties"), store.files());
        assertEquals(List.of("~/creds.properties"), result.filesHoldingToken());
        assertEquals(1, result.secrets());
    }

    @Test
    void reportsASetupThatDoesNotWork(@TempDir Path tmp) throws Exception {
        Path task = tmp.resolve("steps/tool/first-release");
        script(task, "base.sh", "mkdir -p \"$PROJECT\" \"$HOME\"\n");
        script(task, "01-nothing.sh", "# step: Forget the important part\n# kind: edit\n:\n");
        script(task, "verify.sh", "echo 'the library is not published' >&2\nexit 3\n");

        SetupCost.Task result = SetupCost.runTask("tool", task, tmp.resolve("sandbox"), env(tmp.resolve("sandbox")), TOKEN);

        assertFalse(result.verified());
        assertTrue(result.verifyOutput().contains("the library is not published"), result.verifyOutput());
        assertEquals(0, result.secrets());
        assertTrue(result.filesHoldingToken().isEmpty());
    }

    @Test
    void diffCountsLinesLikeAPatch() {
        SetupCost.LineDiff d = SetupCost.diff(List.of("a", "b", "c"), List.of("a", "x", "c", "d"));
        assertEquals(2, d.added());
        assertEquals(1, d.removed());
        SetupCost.LineDiff created = SetupCost.diff(List.of(), List.of("a", "", "  ", "b"));
        assertEquals(2, created.added());
        assertEquals(0, created.removed());
    }
}
