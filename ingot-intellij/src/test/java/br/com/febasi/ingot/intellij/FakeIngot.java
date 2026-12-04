package br.com.febasi.ingot.intellij;

import br.com.febasi.ingot.intellij.cli.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A stand-in for the {@code ingot} executable, started through a shell script that
 * {@link #install} writes. It records its arguments in {@code args.log} and answers from files
 * in its directory, so tests drive the plugin's process handling without the real CLI, git or
 * the network.
 *
 * <ul>
 *   <li>{@code model}, {@code why}, {@code outdated}: print {@code model.json}, {@code why.json},
 *       {@code outdated.json}; {@code outdated} exits 1, as the CLI does after a moved tag.</li>
 *   <li>{@code lock}: writes {@code ingot.lock} in the working directory, or fails with a message
 *       on stderr when {@code lock-fails} exists.</li>
 *   <li>{@code lsp}: a minimal language server. Completion lists the lines of {@code tags.txt};
 *       a manifest opened from a file gets the diagnostics in {@code diagnostics.json}.</li>
 *   <li>Any command sleeps for a minute first when {@code slow} exists.</li>
 * </ul>
 */
public final class FakeIngot {
    private FakeIngot() {}

    /** Writes an executable {@code ingot} script into {@code dir} that runs this class. */
    public static Path install(Path dir) throws IOException {
        String javaExe = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = location(FakeIngot.class) + java.io.File.pathSeparator + location(Json.class);
        Path script = dir.resolve("ingot");
        Files.writeString(script, "#!/bin/sh\nexec '" + javaExe + "' -cp '" + classpath + "' -Dfake.dir='" + dir + "' "
                + FakeIngot.class.getName() + " \"$@\"\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        return script;
    }

    /** The class path root that holds {@code c}: the plugin's class loader reports no code source, so ask for the class file. */
    private static String location(Class<?> c) {
        String resource = c.getName().replace('.', '/') + ".class";
        try {
            java.net.URL url = c.getClassLoader().getResource(resource);
            if ("jar".equals(url.getProtocol())) {
                String file = url.getPath();
                return Path.of(java.net.URI.create(file.substring(0, file.indexOf("!/")))).toString();
            }
            Path root = Path.of(url.toURI());
            for (int i = 0; i < resource.split("/").length; i++) {
                root = root.getParent();
            }
            return root.toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(System.getProperty("fake.dir"));
        Files.writeString(dir.resolve("args.log"), String.join(" ", args) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        if (Files.exists(dir.resolve("slow"))) {
            Thread.sleep(60_000);
        }
        String command = args.length == 0 ? "" : args[0];
        switch (command) {
            case "model" -> print(dir.resolve("model.json"), 0);
            case "why" -> print(dir.resolve("why.json"), 0);
            case "outdated" -> print(dir.resolve("outdated.json"), 1);
            case "lock" -> {
                if (Files.exists(dir.resolve("lock-fails"))) {
                    System.err.println("error: cannot read github.com/acme/money-java from its git host");
                    System.exit(1);
                }
                Files.writeString(Path.of("ingot.lock"), "# written by the fake\n");
                System.out.println("wrote ingot.lock");
            }
            case "lsp" -> serve(dir, System.in, System.out);
            default -> {
                System.err.println("fake ingot: unknown command " + command);
                System.exit(2);
            }
        }
    }

    private static void print(Path file, int status) throws IOException {
        System.out.print(Files.readString(file));
        System.out.flush();
        System.exit(status);
    }

    @SuppressWarnings("unchecked")
    private static void serve(Path dir, InputStream in, PrintStream out) throws IOException {
        while (true) {
            Map<String, Object> m = read(in);
            if (m == null) {
                System.exit(1);
            }
            String method = (String) m.get("method");
            Object id = m.get("id");
            Map<String, Object> params = m.get("params") instanceof Map<?, ?> p ? (Map<String, Object>) p : Map.of();
            switch (method) {
                case "initialize" -> respond(out, id, Map.of("capabilities", Map.of()));
                case "textDocument/didOpen" -> {
                    String uri = (String) ((Map<String, Object>) params.get("textDocument")).get("uri");
                    if (uri.startsWith("file:")) {
                        Path diagnostics = dir.resolve("diagnostics.json");
                        Object list = Files.exists(diagnostics) ? Json.parse(Files.readString(diagnostics)) : List.of();
                        Map<String, Object> publish = new LinkedHashMap<>();
                        publish.put("uri", uri);
                        publish.put("diagnostics", list);
                        send(out, Map.of("jsonrpc", "2.0", "method", "textDocument/publishDiagnostics", "params", publish));
                    }
                }
                case "textDocument/completion" -> {
                    List<Object> items = new ArrayList<>();
                    Path tags = dir.resolve("tags.txt");
                    if (Files.exists(tags)) {
                        for (String line : Files.readAllLines(tags)) {
                            items.add(Map.of("label", line, "detail", "v" + line + " at 0123456789ab"));
                        }
                    }
                    respond(out, id, Map.of("isIncomplete", false, "items", items));
                }
                case "shutdown" -> respond(out, id, null);
                case "exit" -> System.exit(0);
                default -> {
                    // initialized and other notifications need no answer.
                }
            }
        }
    }

    private static void respond(PrintStream out, Object id, Object result) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jsonrpc", "2.0");
        m.put("id", id);
        m.put("result", result);
        send(out, m);
    }

    private static void send(OutputStream out, Map<String, Object> m) throws IOException {
        byte[] body = Json.write(m).getBytes(StandardCharsets.UTF_8);
        out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static Map<String, Object> read(InputStream in) throws IOException {
        int length = -1;
        while (true) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) != '\n') {
                if (b < 0) {
                    return null;
                }
                if (b != '\r') {
                    line.write(b);
                }
            }
            String header = line.toString(StandardCharsets.US_ASCII);
            if (header.isEmpty()) {
                break;
            }
            if (header.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                length = Integer.parseInt(header.substring("content-length:".length()).trim());
            }
        }
        return Json.parseObject(new String(in.readNBytes(length), StandardCharsets.UTF_8));
    }
}
