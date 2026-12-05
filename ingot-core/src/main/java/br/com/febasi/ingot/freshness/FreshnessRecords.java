package br.com.febasi.ingot.freshness;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.manifest.PackagePath;
import br.com.febasi.ingot.source.TaggedVersion;

import br.com.febasi.ingot.version.Version;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the git host of each repository URL had the last time a command read it: the time of
 * the read and every version tag with its commit (docs/freshness.md, ADR-0015). Records live
 * in {@code INGOT_HOME/freshness}, one small file per URL, and never leave the machine.
 *
 * <p>A record is written only by a command that already read the host (a tag listing), never
 * by a read of its own, so keeping it costs no network call. Writing is best effort: a record
 * that cannot be written is skipped, and one that cannot be read is treated as absent, so the
 * record never fails a command.
 */
public final class FreshnessRecords {
    /** The directory under {@code INGOT_HOME}. */
    public static final String DIRECTORY = "freshness";

    private static final String HEADER = "ingot-freshness 1";

    /**
     * One record.
     *
     * @param read when the host was read
     * @param tags the version tags the host had then, of every package of the repository
     *     ({@code v1.2.0} and {@code lib/v1.2.0}, ADR-0016), ascending by precedence
     */
    public record Entry(String url, Instant read, List<TaggedVersion> tags) {
        public Entry {
            tags = List.copyOf(tags);
        }

        /** The version tags of the package in {@code subdir} (empty for the repository root). */
        public List<TaggedVersion> tags(String subdir) {
            return tags.stream().filter(t -> Version.fromTag(t.tag(), subdir).isPresent()).toList();
        }

        /** The tag named {@code tag}, as the host had it. */
        public Optional<TaggedVersion> tag(String tag) {
            return tags.stream().filter(t -> t.tag().equals(tag)).findFirst();
        }
    }

    private final Path dir;

    public FreshnessRecords(Path home) {
        this.dir = home.resolve(DIRECTORY);
    }

    /**
     * The version tags among {@code tags} (tag name to commit) of every package of a
     * repository: a version tag, optionally after a subdirectory prefix ({@code lib/v1.2.0}),
     * ascending by precedence. This is what a record keeps.
     */
    public static List<TaggedVersion> versionTags(Map<String, String> tags) {
        List<TaggedVersion> out = new ArrayList<>();
        tags.forEach((name, commit) -> versionOf(name).ifPresent(v -> out.add(new TaggedVersion(v, name, commit))));
        out.sort(Comparator.comparing(TaggedVersion::version));
        return out;
    }

    /** The version of a tag of any package of a repository: what follows the last {@code /}, as a version tag. */
    private static Optional<Version> versionOf(String tag) {
        String prefix = tag.substring(0, tag.lastIndexOf('/') + 1);
        if (!prefix.isEmpty() && PackagePath.subdirectoryProblem(prefix.substring(0, prefix.length() - 1)) != null) {
            return Optional.empty();
        }
        return Version.fromTag(tag.substring(prefix.length()));
    }

    /** Records that the host of {@code url} had {@code tags} at {@code read}. Never throws. */
    public void write(String url, List<TaggedVersion> tags, Instant read) {
        if (url.indexOf('\n') >= 0 || url.indexOf('\r') >= 0) {
            return;
        }
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        sb.append("url ").append(url).append('\n');
        sb.append("read ").append(read.toEpochMilli()).append('\n');
        for (TaggedVersion t : tags) {
            sb.append("tag ").append(t.tag()).append(' ').append(t.commit()).append('\n');
        }
        Path file = file(url);
        Path tmp = null;
        try {
            Files.createDirectories(dir);
            tmp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
            Files.writeString(tmp, sb, StandardCharsets.UTF_8);
            HomeFiles.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            tmp = null;
        } catch (IOException | RuntimeException e) {
            // Best effort: the record is a hint, never a reason to fail the command that read the host.
        } finally {
            if (tmp != null) {
                try {
                    HomeFiles.deleteIfExists(tmp);
                } catch (IOException e) {
                    // Left for the next write of the same URL to replace.
                }
            }
        }
    }

    /** The record of {@code url}; empty when there is none or it cannot be read. Never contacts a host. */
    public Optional<Entry> read(String url) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file(url), StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
        if (lines.size() < 3 || !lines.get(0).equals(HEADER) || !lines.get(1).equals("url " + url) || !lines.get(2).startsWith("read ")) {
            return Optional.empty();
        }
        Instant read;
        try {
            read = Instant.ofEpochMilli(Long.parseLong(lines.get(2).substring("read ".length())));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        List<TaggedVersion> tags = new ArrayList<>();
        for (String line : lines.subList(3, lines.size())) {
            String[] f = line.split(" ");
            if (f.length != 3 || !f[0].equals("tag")) {
                return Optional.empty();
            }
            Optional<Version> v = versionOf(f[1]);
            if (v.isEmpty()) {
                return Optional.empty();
            }
            tags.add(new TaggedVersion(v.get(), f[1], f[2]));
        }
        tags.sort(Comparator.comparing(TaggedVersion::version));
        return Optional.of(new Entry(url, read, tags));
    }

    private Path file(String url) {
        return dir.resolve(sha256(url).substring(0, 16));
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
