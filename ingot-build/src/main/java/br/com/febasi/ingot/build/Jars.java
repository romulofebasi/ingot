package br.com.febasi.ingot.build;

import br.com.febasi.ingot.IngotException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Reproducible jars, as binary mode writes them (ING-32): a manifest first, a directory entry
 * for every parent, entries sorted and every time fixed, so the bytes depend on the content only.
 */
final class Jars {
    static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final LocalDateTime TIME = LocalDateTime.of(1980, 2, 1, 0, 0);
    private static final String SERVICES = "META-INF/services/";

    private Jars() {}

    /** Every regular file under {@code dir}, by its {@code /} separated relative name, sorted. */
    static SortedMap<String, byte[]> files(Path dir) {
        SortedMap<String, byte[]> out = new TreeMap<>();
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return out;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).sorted().toList()) {
                out.put(dir.relativize(p).toString().replace('\\', '/'), Files.readAllBytes(p));
            }
        } catch (IOException | UncheckedIOException e) {
            throw new IngotException("cannot read " + dir + ": " + e.getMessage(), e);
        }
        return out;
    }

    /**
     * The manifest text: {@code Manifest-Version}, {@code Created-By: Ingot}, then {@code attributes}
     * in order (empty values are left out). Lines are not wrapped at 72 bytes, so a long
     * {@code Class-Path} is wrapped here.
     */
    static byte[] manifest(Map<String, String> attributes) {
        StringBuilder sb = new StringBuilder("Manifest-Version: 1.0\r\nCreated-By: Ingot\r\n");
        attributes.forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                sb.append(wrap(k + ": " + v));
            }
        });
        return sb.append("\r\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String wrap(String line) {
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= 72) {
            return line + "\r\n";
        }
        StringBuilder sb = new StringBuilder();
        int start = 0;
        int width = 72;
        while (start < line.length()) {
            int end = start;
            int size = 0;
            while (end < line.length()) {
                int cp = line.codePointAt(end);
                int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
                if (size + len > width) {
                    break;
                }
                size += len;
                end += Character.charCount(cp);
            }
            sb.append(start == 0 ? "" : " ").append(line, start, end).append("\r\n");
            start = end;
            width = 71;
        }
        return sb.toString();
    }

    /** The jar bytes of {@code files} with {@code manifest}; a manifest among {@code files} is replaced. */
    static byte[] jar(SortedMap<String, byte[]> files, byte[] manifest) {
        SortedMap<String, byte[]> all = new TreeMap<>(files);
        all.remove(MANIFEST);
        TreeSet<String> directories = new TreeSet<>();
        for (String name : all.keySet()) {
            for (int i = name.indexOf('/'); i >= 0; i = name.indexOf('/', i + 1)) {
                directories.add(name.substring(0, i + 1));
            }
        }
        directories.remove("META-INF/");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            entry(zip, "META-INF/", null);
            entry(zip, MANIFEST, manifest);
            SortedMap<String, byte[]> entries = new TreeMap<>();
            directories.forEach(d -> entries.put(d, null));
            all.forEach((name, content) -> {
                if (!name.endsWith("/")) {
                    entries.put(name, content);
                }
            });
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                entry(zip, e.getKey(), e.getValue());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, byte[] content) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTimeLocal(TIME);
        zip.putNextEntry(e);
        if (content != null) {
            zip.write(content);
        }
        zip.closeEntry();
    }

    /**
     * Writes {@code content} to {@code file} unless it already holds exactly these bytes, so an
     * unchanged jar keeps its modification time and does not make its consumers compile again.
     *
     * @return whether the file was written
     */
    static boolean write(Path file, byte[] content) {
        try {
            if (Files.isRegularFile(file) && Files.size(file) == content.length && Arrays.equals(Files.readAllBytes(file), content)) {
                return false;
            }
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), "." + file.getFileName(), ".tmp");
            Files.write(tmp, content);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException e) {
            throw new IngotException("cannot write " + file + ": " + e.getMessage(), e);
        }
    }

    /** What {@link #merge} kept and dropped. */
    record Merged(byte[] jar, int duplicates) {}

    /**
     * One jar with the entries of {@code jars}, in order: no shading and no relocation. The first
     * jar that has an entry wins, except {@code META-INF/services/} files, which are concatenated.
     * Manifests, signatures and {@code module-info.class} of the inputs are left out: the result is
     * neither signed nor a module.
     */
    static Merged merge(List<Path> jars, byte[] manifest) {
        SortedMap<String, byte[]> entries = new TreeMap<>();
        Map<String, ByteArrayOutputStream> services = new LinkedHashMap<>();
        int duplicates = 0;
        for (Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                Enumeration<? extends ZipEntry> all = zip.entries();
                while (all.hasMoreElements()) {
                    ZipEntry e = all.nextElement();
                    String name = e.getName();
                    if (e.isDirectory() || dropped(name)) {
                        continue;
                    }
                    byte[] content;
                    try (InputStream in = zip.getInputStream(e)) {
                        content = in.readAllBytes();
                    }
                    if (name.startsWith(SERVICES) && name.indexOf('/', SERVICES.length()) < 0) {
                        ByteArrayOutputStream s = services.computeIfAbsent(name, n -> new ByteArrayOutputStream());
                        s.writeBytes(content);
                        if (content.length > 0 && content[content.length - 1] != '\n') {
                            s.write('\n');
                        }
                        continue;
                    }
                    if (entries.putIfAbsent(name, content) != null) {
                        duplicates++;
                    }
                }
            } catch (IOException e) {
                throw new IngotException("cannot read " + jar + ": " + e.getMessage(), e);
            }
        }
        services.forEach((name, s) -> entries.put(name, s.toByteArray()));
        return new Merged(jar(entries, manifest), duplicates);
    }

    private static boolean dropped(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        if (upper.equals(MANIFEST) || name.equals("module-info.class") || name.endsWith("/module-info.class")) {
            return true;
        }
        if (upper.startsWith("META-INF/") && upper.indexOf('/', "META-INF/".length()) < 0) {
            return upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC");
        }
        return false;
    }
}
