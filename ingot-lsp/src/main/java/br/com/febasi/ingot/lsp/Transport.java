package br.com.febasi.ingot.lsp;

import br.com.febasi.ingot.json.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The LSP base protocol: messages framed by a {@code Content-Length} header, with UTF-8
 * JSON bodies. Reads happen on one thread; writes are serialized, so responses computed on
 * worker threads never interleave.
 */
final class Transport {
    private final InputStream in;
    private final OutputStream out;

    Transport(InputStream in, OutputStream out) {
        this.in = in;
        this.out = out;
    }

    /** The next message body, or {@code null} at the end of the input. */
    String read() throws IOException {
        int length = -1;
        while (true) {
            String line = headerLine();
            if (line == null) {
                return null;
            }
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
                    throw new IOException("invalid Content-Length header: " + line, e);
                }
            }
        }
        byte[] body = in.readNBytes(length);
        if (body.length < length) {
            return null;
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    /** A header line without its line terminator, or {@code null} at the end of the input. */
    private String headerLine() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (true) {
            int b = in.read();
            if (b < 0) {
                return null;
            }
            if (b == '\n') {
                String s = line.toString(StandardCharsets.US_ASCII);
                return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
            }
            line.write(b);
        }
    }

    synchronized void write(Object message) throws IOException {
        byte[] body = Json.write(message).getBytes(StandardCharsets.UTF_8);
        out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }
}
