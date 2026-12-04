package br.com.febasi.ingot.intellij.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** The client side of the conversation with {@code ingot lsp}, against a scripted server. */
public class LspSessionTest {
    private static String frame(String json) {
        return "Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + json;
    }

    /** The messages the client wrote, decoded. */
    private static List<Map<String, Object>> sent(ByteArrayOutputStream out) {
        String all = out.toString(StandardCharsets.UTF_8);
        List<Map<String, Object>> messages = new ArrayList<>();
        int i = 0;
        while (i < all.length()) {
            int colon = all.indexOf(':', i);
            int end = all.indexOf("\r\n\r\n", i);
            int length = Integer.parseInt(all.substring(colon + 1, end).trim());
            messages.add(Json.parseObject(all.substring(end + 4, end + 4 + length)));
            i = end + 4 + length;
        }
        return messages;
    }

    @Test
    public void listsTagsThroughCompletionAndAnswersServerRequests() throws IOException {
        String server = frame("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"capabilities\":{}}}")
                + frame("{\"jsonrpc\":\"2.0\",\"id\":\"s1\",\"method\":\"workspace/configuration\",\"params\":{}}")
                + frame("{\"jsonrpc\":\"2.0\",\"method\":\"window/logMessage\",\"params\":{\"type\":3,\"message\":\"hi\"}}")
                + frame("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"isIncomplete\":false,\"items\":["
                        + "{\"label\":\"1.10.2\",\"detail\":\"v1.10.2 at 88b30ab89da2\"},"
                        + "{\"label\":\"compile\",\"detail\":\"not a version\"},"
                        + "{\"label\":\"2.0.0-rc.1\",\"detail\":\"v2.0.0-rc.1 at 51d675196729 (pre-release)\"}]}}")
                + frame("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":null}");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        LspSession s = new LspSession(new ByteArrayInputStream(server.getBytes(StandardCharsets.UTF_8)), out);
        s.initialize();
        List<LspQueries.Tag> tags = LspQueries.tags(s, "github.com/spf13/cobra");
        s.shutdown();

        assertEquals(List.of("1.10.2", "2.0.0-rc.1"), tags.stream().map(LspQueries.Tag::version).toList());
        assertEquals("v1.10.2 at 88b30ab89da2", tags.getFirst().detail());

        List<Map<String, Object>> sent = sent(out);
        assertEquals(List.of("initialize", "initialized", "textDocument/didOpen", "textDocument/completion", "s1-reply", "shutdown", "exit"),
                sent.stream().map(m -> m.get("method") != null ? (String) m.get("method") : m.get("id") + "-reply").toList());
        @SuppressWarnings("unchecked")
        Map<String, Object> doc = (Map<String, Object>) ((Map<String, Object>) sent.get(2).get("params")).get("textDocument");
        String text = (String) doc.get("text");
        assertTrue(text, text.contains("\"github.com/spf13/cobra\" = \"0.0.0\""));
        @SuppressWarnings("unchecked")
        Map<String, Object> position = (Map<String, Object>) ((Map<String, Object>) sent.get(3).get("params")).get("position");
        // Inside the version string, right after its opening quote.
        assertEquals(Map.of("line", 4L, "character", (long) "\"github.com/spf13/cobra\" = \"".length()), position);
    }

    @Test
    public void keepsOnlyTheLockDiagnosticsOfTheManifest() throws IOException {
        String uri = "file:///work/billing/ingot.toml";
        String server = frame("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"capabilities\":{}}}")
                + frame("{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"uri\":\"" + uri + "\",\"diagnostics\":["
                        + "{\"range\":{\"start\":{\"line\":6,\"character\":0},\"end\":{\"line\":6,\"character\":3}},\"code\":\"lock-stale\",\"message\":\"ingot.lock is out of date\"},"
                        + "{\"range\":{\"start\":{\"line\":7,\"character\":0},\"end\":{\"line\":7,\"character\":3}},\"code\":\"update-available\",\"message\":\"1.5.0 is out\"},"
                        + "{\"range\":{\"start\":{\"line\":8,\"character\":0},\"end\":{\"line\":8,\"character\":3}},\"code\":\"tag-moved\",\"message\":\"v0.9.0 moved\"}]}}");
        LspSession s = new LspSession(new ByteArrayInputStream(server.getBytes(StandardCharsets.UTF_8)), new ByteArrayOutputStream());
        s.initialize();
        List<LspQueries.LockProblem> problems = LspQueries.lockProblems(s, uri, "[package]\nname = \"billing\"\n");
        assertEquals(List.of(new LspQueries.LockProblem("lock-stale", "ingot.lock is out of date", 6),
                new LspQueries.LockProblem("tag-moved", "v0.9.0 moved", 8)), problems);
    }

    @Test
    public void failsOnAServerThatEndsOrSendsGarbage() {
        for (String server : List.of("", "Content-Length: 5\r\n\r\n{\"a\"", "Content-Length: 999999999\r\n\r\n",
                frame("[1, 2]"), frame("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32600,\"message\":\"no\"}}"))) {
            LspSession s = new LspSession(new ByteArrayInputStream(server.getBytes(StandardCharsets.UTF_8)), new ByteArrayOutputStream());
            assertThrows(server, IOException.class, s::initialize);
        }
    }
}
