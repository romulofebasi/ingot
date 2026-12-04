package br.com.febasi.ingot.intellij.cli;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A short, synchronous conversation with {@code ingot lsp} over its standard streams: the
 * plugin asks the language server what it already computes, instead of doing it again (ADR-0006).
 * Two questions are asked: the tags of a repository (completion inside a version string, the
 * only listing the CLI offers) and the lock diagnostics of a manifest (offline).
 *
 * <p>One thread drives the session. Reads block, so the caller bounds the session by
 * destroying the process on timeout or cancellation; a read then fails and the session ends.
 */
public final class LspSession {
    /** A message body larger than this is refused; real ones are a few kilobytes. */
    static final int MAX_MESSAGE = 8 * 1024 * 1024;

    private final InputStream in;
    private final OutputStream out;
    private final Map<String, List<Map<String, Object>>> diagnostics = new HashMap<>();
    private int nextId = 1;

    public LspSession(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    /** {@code initialize} and {@code initialized}; returns the server's capabilities result. */
    public Map<String, Object> initialize() throws IOException {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("processId", ProcessHandle.current().pid());
        params.put("rootUri", null);
        params.put("capabilities", Map.of());
        Map<String, Object> result = asObject(request("initialize", params));
        notify("initialized", Map.of());
        return result;
    }

    /** {@code textDocument/didOpen} of {@code text} at {@code uri}. */
    public void open(String uri, String text) throws IOException {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("uri", uri);
        doc.put("languageId", "toml");
        doc.put("version", 1);
        doc.put("text", text);
        notify("textDocument/didOpen", Map.of("textDocument", doc));
    }

    /** The completion items at a zero-based position of {@code uri}. */
    public List<Map<String, Object>> completion(String uri, int line, int character) throws IOException {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("textDocument", Map.of("uri", uri));
        params.put("position", Map.of("line", line, "character", character));
        Object result = request("textDocument/completion", params);
        if (result instanceof List<?>) {
            return objects(result);
        }
        Map<String, Object> list = asObject(result);
        return objects(list.get("items"));
    }

    /** The diagnostics the server publishes for {@code uri}; waits for the first publication. */
    public List<Map<String, Object>> diagnostics(String uri) throws IOException {
        while (!diagnostics.containsKey(uri)) {
            handle(read());
        }
        return diagnostics.get(uri);
    }

    /** {@code shutdown} then {@code exit}, so the server ends with status 0. */
    public void shutdown() throws IOException {
        request("shutdown", null);
        notify("exit", null);
    }

    private Object request(String method, Object params) throws IOException {
        int id = nextId++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jsonrpc", "2.0");
        m.put("id", id);
        m.put("method", method);
        if (params != null) {
            m.put("params", params);
        }
        write(m);
        while (true) {
            Map<String, Object> message = read();
            if (message.get("method") == null && Long.valueOf(id).equals(message.get("id"))) {
                if (message.get("error") instanceof Map<?, ?> error) {
                    throw new IOException("ingot lsp: " + method + " failed: " + error.get("message"));
                }
                return message.get("result");
            }
            handle(message);
        }
    }

    /** Keeps published diagnostics; answers a request from the server with an error, since this client offers nothing. */
    private void handle(Map<String, Object> message) throws IOException {
        Object method = message.get("method");
        if ("textDocument/publishDiagnostics".equals(method)) {
            Map<String, Object> params = asObject(message.get("params"));
            if (params.get("uri") instanceof String uri) {
                diagnostics.put(uri, objects(params.get("diagnostics")));
            }
        } else if (method != null && message.containsKey("id")) {
            Map<String, Object> reply = new LinkedHashMap<>();
            reply.put("jsonrpc", "2.0");
            reply.put("id", message.get("id"));
            reply.put("error", Map.of("code", -32601, "message", "not supported by this client"));
            write(reply);
        }
    }

    private void notify(String method, Object params) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jsonrpc", "2.0");
        m.put("method", method);
        if (params != null) {
            m.put("params", params);
        }
        write(m);
    }

    private void write(Map<String, Object> message) throws IOException {
        byte[] body = Json.write(message).getBytes(StandardCharsets.UTF_8);
        out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private Map<String, Object> read() throws IOException {
        int length = -1;
        while (true) {
            String line = headerLine();
            if (line.isEmpty()) {
                if (length >= 0) {
                    break;
                }
                continue;
            }
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().toLowerCase(Locale.ROOT).equals("content-length")) {
                try {
                    length = Integer.parseInt(line.substring(colon + 1).trim());
                } catch (NumberFormatException e) {
                    throw new IOException("ingot lsp sent an invalid Content-Length: " + line);
                }
                if (length < 0 || length > MAX_MESSAGE) {
                    throw new IOException("ingot lsp sent a message of " + length + " bytes");
                }
            }
        }
        byte[] body = in.readNBytes(length);
        if (body.length != length) {
            throw new EOFException("ingot lsp ended in the middle of a message");
        }
        try {
            return Json.parseObject(new String(body, StandardCharsets.UTF_8));
        } catch (Json.JsonException e) {
            throw new IOException("ingot lsp sent a message that is not a JSON object: " + e.getMessage(), e);
        }
    }

    private String headerLine() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("ingot lsp closed its output");
            }
            if (b == '\n') {
                String s = line.toString(StandardCharsets.US_ASCII);
                return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
            }
            if (line.size() > 1024) {
                throw new IOException("ingot lsp sent a header line longer than 1024 bytes");
            }
            line.write(b);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object o) throws IOException {
        if (o instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        throw new IOException("ingot lsp sent " + (o == null ? "null" : "a " + o.getClass().getSimpleName()) + " where an object was expected");
    }

    private static List<Map<String, Object>> objects(Object o) throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o == null) {
            return out;
        }
        if (!(o instanceof List<?> l)) {
            throw new IOException("ingot lsp sent a value where an array was expected");
        }
        for (Object item : l) {
            out.add(asObject(item));
        }
        return out;
    }
}
