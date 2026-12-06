package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.parallel.Threads;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.SafeTree;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Writes the files of a commit, below one directory of its tree, into a fresh directory (ING-51,
 * docs/release.md#how-a-version-is-built). Unlike {@code git archive}, it applies none of the
 * tree's {@code .gitattributes} ({@code export-ignore}, {@code export-subst}), so what is written is
 * exactly what the commit holds: the list comes from {@code git ls-tree -r -z} and every blob is
 * streamed from one {@code git cat-file --batch} process to its file, never held whole in memory.
 *
 * <p>Paths are written below the target with {@link SafeTree}, so no name can leave it, and names
 * that fold together on macOS or Windows are refused. A symbolic link is written as a plain file
 * holding its target, and a submodule is skipped: neither can make a build read outside the tree.
 */
public final class TreeExport {
    private static final int COPY_BUFFER = 64 * 1024;
    private static final long EXIT_WAIT_MILLIS = 2000;

    private TreeExport() {}

    /** One blob of the listing. */
    private record Entry(String oid, String path) {}

    /**
     * Writes the files of {@code commit} under {@code path} (relative to the repository root,
     * with {@code /}; empty for the whole tree) into {@code into}, at their paths from the root.
     *
     * @param repo a directory of the repository
     * @param what names the tree in errors
     * @return how many files were written
     */
    public static int export(GitRunner git, Path repo, String commit, String path, Path into, String what) {
        // The directory is a name: --literal-pathspecs keeps ":", "*" and "[" from being pathspec magic or patterns.
        List<String> args = new ArrayList<>(List.of("--literal-pathspecs", "ls-tree", "-r", "-z", "--full-tree", "--end-of-options", commit));
        if (!path.isEmpty()) {
            args.add("--");
            args.add(path);
        }
        String listing = git.check(repo, args).out();
        List<Entry> entries = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        for (String record : listing.split("\0")) {
            if (record.isEmpty()) {
                continue;
            }
            int tab = record.indexOf('\t');
            String[] meta = record.substring(0, Math.max(tab, 0)).split(" ");
            if (tab < 0 || meta.length != 3) {
                throw new IngotException("unexpected git ls-tree output for " + what + ": " + record);
            }
            if (!meta[1].equals("blob")) {
                continue; // a submodule (commit) has no content in this repository
            }
            entries.add(new Entry(meta[2], record.substring(tab + 1)));
            paths.add(record.substring(tab + 1));
        }
        SafeTree.checkFolding(paths, what);
        Process p = git.start(repo, List.of("cat-file", "--batch"));
        // Drained like GitRunner.run, so git never blocks on a full error pipe; kept for the message.
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        Thread errReader = Threads.start(() -> {
            try (InputStream in = p.getErrorStream()) {
                in.transferTo(errors);
            } catch (IOException ignored) {
                // The process is gone.
            }
        });
        Thread writer = Threads.start(() -> {
            try (OutputStream in = p.getOutputStream()) {
                for (Entry e : entries) {
                    in.write((e.oid() + "\n").getBytes(StandardCharsets.US_ASCII));
                }
            } catch (IOException ignored) {
                // git exited early; reading its answers reports why.
            }
        });
        try (InputStream out = new BufferedInputStream(p.getInputStream(), COPY_BUFFER)) {
            byte[] buffer = new byte[COPY_BUFFER];
            for (Entry e : entries) {
                String header = line(out);
                String[] f = header.split(" ");
                if (f.length != 3 || !f[0].equals(e.oid()) || !f[1].equals("blob")) {
                    throw new IngotException("git cat-file answered \"" + header + "\" for " + e.path() + " of " + what);
                }
                long size = Long.parseLong(f[2]);
                Path file = SafeTree.prepare(into, e.path(), true, what);
                try (OutputStream to = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    long left = size;
                    while (left > 0) {
                        int n = out.read(buffer, 0, (int) Math.min(buffer.length, left));
                        if (n < 0) {
                            throw new EOFException("git cat-file ended inside " + e.path());
                        }
                        to.write(buffer, 0, n);
                        left -= n;
                    }
                }
                if (out.read() != '\n') {
                    throw new EOFException("git cat-file cut the answer for " + e.path() + " short");
                }
            }
            writer.join();
            return entries.size();
        } catch (IOException | NumberFormatException e) {
            String stderr;
            synchronized (errors) {
                stderr = errors.toString(StandardCharsets.UTF_8).strip();
            }
            throw new IngotException("cannot export " + what + ": " + e.getMessage() + (stderr.isEmpty() ? "" : " (" + stderr + ")"), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted while exporting " + what, e);
        } finally {
            try {
                p.getOutputStream().close();
            } catch (IOException ignored) {
                // Already closed.
            }
            try {
                if (!p.waitFor(EXIT_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
            errReader.interrupt();
        }
    }

    private static String line(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("git cat-file ended");
            }
            if (b == '\n') {
                return line.toString(StandardCharsets.UTF_8);
            }
            line.write(b);
        }
    }
}
