package br.com.febasi.ingot.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code ingot lsp} as an editor starts it: a child process spoken to over its real stdin and stdout. */
class LspCommandTest {
    @TempDir
    Path tmp;

    private static void send(OutputStream in, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        in.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        in.write(body);
        in.flush();
    }

    /** Splits a stream of framed messages into bodies, failing on anything that is not a frame. */
    private static List<String> frames(byte[] out) {
        List<String> bodies = new ArrayList<>();
        String s = new String(out, StandardCharsets.UTF_8);
        int i = 0;
        while (i < s.length()) {
            int end = s.indexOf("\r\n\r\n", i);
            assertTrue(end > 0 && s.startsWith("Content-Length: ", i), "stdout must carry only LSP frames: " + s.substring(i));
            int length = Integer.parseInt(s.substring(i + "Content-Length: ".length(), end));
            byte[] rest = s.substring(end + 4).getBytes(StandardCharsets.UTF_8);
            String body = new String(rest, 0, length, StandardCharsets.UTF_8);
            bodies.add(body);
            i = end + 4 + body.length();
        }
        return bodies;
    }

    @Test
    void lspServesOverStdioAndExitsCleanlyAfterShutdown() throws Exception {
        String java = ProcessHandle.current().info().command().orElse("java");
        ProcessBuilder pb = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), Main.class.getName(), "lsp", "--stdio");
        pb.environment().put("INGOT_HOME", tmp.resolve("home").toString());
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        try (OutputStream in = p.getOutputStream()) {
            send(in, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"processId\":null,\"rootUri\":null,\"capabilities\":{}}}");
            send(in, "{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
            send(in, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\"}");
            send(in, "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream o = p.getInputStream()) {
            o.transferTo(out);
        }
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "the server exits after exit");
        assertEquals(0, p.exitValue(), "shutdown before exit ends with 0");

        List<String> bodies = frames(out.toByteArray());
        assertEquals(2, bodies.size(), bodies.toString());
        assertTrue(bodies.get(0).replaceAll("\\s", "").contains("\"id\":1,\"result\":{\"capabilities\":"), bodies.get(0));
        assertTrue(bodies.get(0).replaceAll("\\s", "").contains("\"hoverProvider\":true"), bodies.get(0));
        assertTrue(bodies.get(1).replaceAll("\\s", "").contains("\"id\":2,\"result\":null"), bodies.get(1));
    }
}
