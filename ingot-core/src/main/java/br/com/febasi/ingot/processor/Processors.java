package br.com.febasi.ingot.processor;

import br.com.febasi.ingot.HomeFiles;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.lock.ProcessorLockEntry;
import br.com.febasi.ingot.lock.ProcessorPath;
import br.com.febasi.ingot.manifest.AnnotationProcessor;
import br.com.febasi.ingot.manifest.Manifest;
import br.com.febasi.ingot.resolve.Resolution;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import br.com.febasi.ingot.source.git.MirrorLock;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Annotation processors of packages (ADR-0020): the root manifest's consent, and the pins of
 * every processor jar in {@code ingot.lock}. JDK only: the integration resolves each processor
 * path with the host tool (or ingot-maven-resolver in standalone mode) and hands the files here
 * before any processor runs. Nothing here runs or downloads a processor.
 */
public final class Processors {
    /**
     * The package key of the root package in {@code [[processor]]} entries (standalone mode, where
     * the root runs its own processors without consent): it has no package path.
     */
    public static final String ROOT = ".";

    private Processors() {}

    /**
     * A package of the build list that declares processors its consumer does not allow.
     *
     * @param options the package's processor options ({@code key=value}), which the processors receive
     */
    public record Denied(String path, String version, List<AnnotationProcessor> processors, List<String> options) {
        public Denied {
            processors = List.copyOf(processors);
            options = List.copyOf(options);
        }
    }

    /** One jar of a package's resolved processor path. */
    public record Jar(String artifact, String version, Path file) {}

    /**
     * The packages of {@code resolution} whose declared processors {@code root}'s
     * {@code [allow-processors]} does not all allow, each with the processors it lacks, in build
     * list order. Only the root's table counts; the root and the workspace members are not in the
     * build list and need no consent.
     */
    public static List<Denied> denied(Manifest root, Resolution resolution) {
        List<Denied> out = new ArrayList<>();
        for (ResolvedPackage p : resolution.packages()) {
            List<String> allowed = root.allowedProcessors().getOrDefault(p.path(), List.of());
            List<AnnotationProcessor> missing = p.manifest().build().processors().stream()
                    .filter(ap -> !allowed.contains(ap.coordinate())).toList();
            if (!missing.isEmpty()) {
                out.add(new Denied(p.path(), p.version(), missing, p.manifest().build().optionArguments()));
            }
        }
        return out;
    }

    /**
     * Fails, before anything is compiled, when a package of the build list declares a processor
     * the root manifest does not allow. The message names every such package and processor and
     * the {@code [allow-processors]} lines that would allow them.
     */
    public static void requireAllowed(Manifest root, Resolution resolution) {
        List<Denied> denied = denied(root, resolution);
        if (denied.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (Denied d : denied) {
            sb.append(sb.isEmpty() ? "" : "; ").append(d.path()).append(' ').append(d.version()).append(" declares ")
                    .append(String.join(", ", d.processors().stream().map(AnnotationProcessor::spelling).toList()))
                    .append(d.options().isEmpty() ? "" : " with the options " + String.join(", ", d.options()));
        }
        throw new IngotException("annotation processors that ingot.toml does not allow: " + sb
                + ". Processors run code at build time, with your permissions, so a dependency runs them only when the"
                + " root manifest allows each one; allowing a processor allows every jar of its processor path, its own"
                + " dependencies included. Review them, and to allow them add to ingot.toml:\n\n"
                + consentLines(root, denied) + "\n(docs/manifest.md#annotation-processors)");
    }

    /**
     * The {@code [allow-processors]} table that allows what {@code root} already allows and
     * {@code denied}, one line per package that needs a change.
     */
    public static String consentLines(Manifest root, List<Denied> denied) {
        StringBuilder sb = new StringBuilder("[allow-processors]\n");
        for (Denied d : denied) {
            List<String> all = new ArrayList<>(root.allowedProcessors().getOrDefault(d.path(), List.of()));
            d.processors().forEach(ap -> all.add(ap.coordinate()));
            sb.append(line(d.path(), all)).append('\n');
        }
        return sb.toString();
    }

    /** {@code "path" = ["maven:g:a", ...]}. */
    public static String line(String path, List<String> coordinates) {
        return "\"" + path + "\" = [" + String.join(", ", coordinates.stream().map(c -> "\"maven:" + c + "\"").toList()) + "]";
    }

    /**
     * Checks the resolved processor path of {@code pkg} against the {@code [[processor]]} entries
     * of {@code dir/ingot.lock}, and records it there (ADR-0020 rule 8):
     * <ul>
     *   <li>a jar whose artifact and version are pinned, for any package, with another SHA-256 is
     *       refused, always: a released processor was replaced or a cache was tampered with;</li>
     *   <li>a jar that is not pinned is recorded, or with {@code locked} refused;</li>
     *   <li>an entry of {@code pkg} the path no longer has is removed, or with {@code locked} refused.</li>
     * </ul>
     * The lock is rewritten atomically, under an operating system lock, only when it changed.
     *
     * @return whether {@code ingot.lock} was written
     */
    public static boolean verify(Path dir, String pkg, List<String> declared, List<Jar> jars, boolean locked) {
        List<ProcessorLockEntry> path = new ArrayList<>();
        for (Jar j : jars) {
            path.add(new ProcessorLockEntry(pkg, j.artifact(), j.version(), sha256(j.file())));
        }
        if (locked) {
            return check(dir, pkg, declared, path, true);
        }
        MirrorLock guard = MirrorLock.acquire(dir.resolve(".ingot").resolve(Lockfile.FILE_NAME));
        try {
            return check(dir, pkg, declared, path, false);
        } finally {
            guard.close();
        }
    }

    /**
     * The pinned processor path of {@code pkg}, when {@code lock} answers for it alone: its
     * {@code [[processor-path]]} record names exactly the {@code declared} processors
     * ({@code group:artifact:version}, in order), its digest matches the package's
     * {@code [[processor]]} entries, and every declared processor is one of them. Otherwise empty:
     * the entries were edited by hand, or written for other processors, and the path must be
     * resolved again (ADR-0020 rule 8).
     */
    public static Optional<List<ProcessorLockEntry>> pinned(Lockfile lock, String pkg, List<String> declared) {
        List<ProcessorLockEntry> entries = lock.processors().stream().filter(e -> e.pkg().equals(pkg)).toList();
        Optional<ProcessorPath> record = lock.processorPath(pkg);
        if (record.isEmpty() || !record.get().answers(declared, entries)) {
            return Optional.empty();
        }
        for (String gav : declared) {
            if (entries.stream().noneMatch(e -> e.gav().equals(gav))) {
                return Optional.empty();
            }
        }
        return Optional.of(entries);
    }

    private static boolean check(Path dir, String pkg, List<String> declared, List<ProcessorLockEntry> path, boolean locked) {
        Optional<Lockfile> read = Lockfile.read(dir);
        if (read.isEmpty()) {
            throw new IngotException("there is no " + Lockfile.FILE_NAME + " in " + dir + " to pin the annotation processors of "
                    + pkg + " in; run `ingot lock` first");
        }
        Lockfile lock = read.get();
        List<String> problems = new ArrayList<>();
        for (ProcessorLockEntry e : path) {
            for (ProcessorLockEntry pinned : lock.processors()) {
                if (pinned.artifact().equals(e.artifact()) && pinned.version().equals(e.version()) && !pinned.hash().equals(e.hash())) {
                    throw new IngotException("the annotation processor jar " + e.gav() + " of " + pkg + " has " + e.hash() + ", but "
                            + Lockfile.FILE_NAME + " pins " + pinned.hash() + (pinned.pkg().equals(pkg) ? "" : " (for " + pinned.pkg() + ")")
                            + ". It was not run. A released processor was replaced, or a cache was tampered with: investigate, and"
                            + " accept the new bytes only by deleting its [[processor]] entries from " + Lockfile.FILE_NAME
                            + " (docs/lockfile.md#annotation-processors)");
                }
            }
        }
        List<ProcessorLockEntry> before = lock.processors().stream().filter(e -> e.pkg().equals(pkg)).toList();
        for (ProcessorLockEntry e : path) {
            if (!before.contains(e)) {
                problems.add("adds " + e.gav());
            }
        }
        for (ProcessorLockEntry e : before) {
            if (!path.contains(e)) {
                problems.add("removes " + e.gav());
            }
        }
        ProcessorPath record = ProcessorPath.of(pkg, declared, path);
        if (problems.isEmpty() && !lock.processorPath(pkg).equals(Optional.of(record))) {
            problems.add("its [[processor-path]] record does not match the entries and the declared processors"
                    + " (the section was edited by hand, or resolved for other processors)");
        }
        if (problems.isEmpty()) {
            return false;
        }
        if (locked) {
            throw new IngotException("the annotation processor path of " + pkg + " is not locked: " + String.join(", ", problems)
                    + ". Build once without locked to record it in " + Lockfile.FILE_NAME + ", review and commit the result");
        }
        List<ProcessorLockEntry> next = new ArrayList<>(lock.processors().stream().filter(e -> !e.pkg().equals(pkg)).toList());
        next.addAll(path);
        List<ProcessorPath> records = new ArrayList<>(lock.processorPaths().stream().filter(e -> !e.pkg().equals(pkg)).toList());
        records.add(record);
        write(dir, lock.withProcessors(next, records));
        return true;
    }

    private static void write(Path dir, Lockfile lock) {
        Path file = dir.resolve(Lockfile.FILE_NAME);
        try {
            Path tmp = Files.createTempFile(dir, "." + Lockfile.FILE_NAME, ".tmp");
            Files.writeString(tmp, lock.render(), StandardCharsets.UTF_8);
            HomeFiles.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IngotException("cannot write " + file + ": " + e.getMessage(), e);
        }
    }

    /** {@code sha256:} and the hex SHA-256 of {@code file}. */
    public static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                digest.update(buffer, 0, n);
            }
            return "sha256:" + HexFormat.of().formatHex(digest.digest());
        } catch (IOException e) {
            throw new IngotException("cannot read the annotation processor jar " + file + ": " + e.getMessage(), e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JDK provides SHA-256", e);
        }
    }
}
