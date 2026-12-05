package br.com.febasi.ingot.source.git;

import br.com.febasi.ingot.parallel.Threads;
import br.com.febasi.ingot.IngotException;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One {@code git cat-file --batch} process in a mirror, kept open so that every object a
 * command reads from that mirror (commit checks, manifests, trees and blobs) goes through one
 * process instead of one process per read (ING-56, docs/architecture.md, Reading mirrors).
 *
 * <p>Requests are object names, one per line; for each, git answers the object's id, type and
 * size followed by its content, or that it is missing. A name may be any revision expression
 * git accepts, such as {@code <commit>^{commit}} or {@code <commit>:<path>}. git looks for an
 * object it does not find in the packs it loaded once more after scanning the pack directory
 * again, so a reader also sees objects fetched into the mirror after it started.
 *
 * <p>One request runs at a time; concurrent callers wait their turn. A caller is interruptible
 * while it waits and while git answers: an interrupted read (a parallel batch being closed)
 * kills the process, and the reader is then broken, so the next read fails until a new reader
 * is started. {@link #close} ends the process on every path: it closes git's input, so git
 * exits, and kills it if it has not exited shortly after.
 */
final class CatFile implements AutoCloseable {
    /** An object as git answered it; {@code content} is the raw object, without a header. */
    record GitObject(String oid, String type, byte[] content) {}

    /** How long {@link #close} waits for git to exit after its input closed. */
    private static final long EXIT_WAIT_MILLIS = 2000;
    /** The most stderr kept for a failure message. */
    private static final int MAX_STDERR = 4096;

    private final Path mirror;
    private final Process process;
    private final OutputStream stdin;
    private final InputStream stdout;
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private final Thread stderrReader;
    private final ReentrantLock turn = new ReentrantLock();
    private volatile boolean broken;
    private final AtomicBoolean closed = new AtomicBoolean();

    private CatFile(Path mirror, Process process) {
        this.mirror = mirror;
        this.process = process;
        this.stdin = process.getOutputStream();
        this.stdout = new BufferedInputStream(process.getInputStream(), 1 << 16);
        this.stderrReader = Threads.start(this::drainStderr);
    }

    /** Starts {@code git cat-file --batch} in {@code mirror}. */
    static CatFile start(GitRunner git, Path mirror) {
        return new CatFile(mirror, git.start(mirror, List.of("cat-file", "--batch")));
    }

    /** Whether this reader can no longer answer: it was closed, killed or git failed. */
    boolean broken() {
        return broken || closed.get();
    }

    /** The object {@code name} names, or {@code null} when the mirror does not have it. */
    GitObject read(String name) {
        return read(List.of(name)).get(0);
    }

    /**
     * The objects {@code names} name, in the same order, {@code null} for each the mirror does
     * not have. The names are written while the answers are read, so a long request cannot
     * fill both pipes and stall.
     */
    List<GitObject> read(List<String> names) {
        for (String name : names) {
            if (name.isEmpty() || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("not an object name for git cat-file: " + name);
            }
        }
        if (names.isEmpty()) {
            return List.of();
        }
        try {
            turn.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IngotException("interrupted while waiting to read objects from " + mirror, e);
        }
        try {
            if (broken()) {
                throw new IngotException("cannot read objects from " + mirror + ": its git cat-file process has ended");
            }
            CompletableFuture<List<GitObject>> answer = new CompletableFuture<>();
            Thread exchange = Threads.start(() -> {
                try {
                    answer.complete(exchange(names));
                } catch (Throwable t) {
                    answer.completeExceptionally(t);
                }
            });
            try {
                return answer.get();
            } catch (InterruptedException e) {
                // Cancelled: the exchange may be blocked on a pipe, which no interrupt reaches.
                kill();
                joinQuietly(exchange);
                Thread.currentThread().interrupt();
                throw new IngotException("interrupted while reading objects from " + mirror, e);
            } catch (ExecutionException e) {
                kill();
                joinQuietly(exchange);
                throw new IngotException("cannot read objects from " + mirror + " with git cat-file: "
                        + e.getCause().getMessage() + stderrSuffix(), e.getCause());
            }
        } finally {
            turn.unlock();
        }
    }

    private List<GitObject> exchange(List<String> names) throws IOException, InterruptedException {
        Thread writer = Threads.start(() -> {
            try {
                StringBuilder request = new StringBuilder();
                for (String name : names) {
                    request.append(name).append('\n');
                }
                stdin.write(request.toString().getBytes(StandardCharsets.UTF_8));
                stdin.flush();
            } catch (IOException ignored) {
                // git ended; reading its answers reports it.
            }
        });
        List<GitObject> out = new ArrayList<>(names.size());
        for (String name : names) {
            out.add(answer(name));
        }
        writer.join();
        return Collections.unmodifiableList(out);
    }

    /** Reads git's answer for {@code name}. */
    private GitObject answer(String name) throws IOException {
        String header = line();
        if (header.equals(name + " missing") || header.equals(name + " ambiguous")) {
            return null;
        }
        String[] f = header.split(" ");
        if (f.length != 3 || !hex(f[0])) {
            throw new IOException("unexpected answer for " + name + ": " + header);
        }
        int size;
        try {
            size = Integer.parseInt(f[2]);
        } catch (NumberFormatException e) {
            throw new IOException("unexpected answer for " + name + ": " + header, e);
        }
        if (size < 0) {
            throw new IOException("unexpected answer for " + name + ": " + header);
        }
        byte[] content = stdout.readNBytes(size);
        if (content.length != size || stdout.read() != '\n') {
            throw new EOFException("the answer for " + name + " was cut short");
        }
        return new GitObject(f[0], f[1], content);
    }

    private String line() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(128);
        while (true) {
            int b = stdout.read();
            if (b < 0) {
                throw new EOFException("git cat-file ended");
            }
            if (b == '\n') {
                return line.toString(StandardCharsets.UTF_8);
            }
            line.write(b);
        }
    }

    private static boolean hex(String s) {
        if (s.length() != 40 && s.length() != 64) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) {
                return false;
            }
        }
        return true;
    }

    /** Ends git at once, and the helpers it started, if any; the reader is broken afterwards. */
    private void kill() {
        broken = true;
        List<ProcessHandle> started = new ArrayList<>(process.descendants().toList());
        started.add(process.toHandle());
        started.forEach(ProcessHandle::destroyForcibly);
        started.forEach(h -> h.onExit().join());
    }

    /**
     * Closes git's input, which ends git, and waits for it; kills it if it has not exited
     * shortly. Safe to call more than once and from any thread.
     */
    @Override
    public void close() {
        if (closed.get()) {
            return;
        }
        // A request in flight on another thread finishes first; one that does not finish soon
        // is cut off below.
        boolean mine = false;
        try {
            mine = turn.tryLock(EXIT_WAIT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        try {
            closeProcess();
        } finally {
            if (mine) {
                turn.unlock();
            }
        }
    }

    private void closeProcess() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            stdin.close();
        } catch (IOException ignored) {
            // git already ended.
        }
        boolean exited = false;
        try {
            exited = process.waitFor(EXIT_WAIT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!exited) {
            kill();
        }
        try {
            stdout.close();
        } catch (IOException ignored) {
            // Nothing left to read.
        }
        joinQuietly(stderrReader);
    }

    private void drainStderr() {
        byte[] buffer = new byte[1024];
        try (InputStream err = process.getErrorStream()) {
            int n;
            while ((n = err.read(buffer)) >= 0) {
                synchronized (stderr) {
                    if (stderr.size() < MAX_STDERR) {
                        stderr.write(buffer, 0, Math.min(n, MAX_STDERR - stderr.size()));
                    }
                }
            }
        } catch (IOException ignored) {
            // The process ended.
        }
    }

    private String stderrSuffix() {
        String text;
        synchronized (stderr) {
            text = stderr.toString(StandardCharsets.UTF_8).strip();
        }
        return text.isEmpty() ? "" : " (" + text + ")";
    }

    /** Waits for {@code t} to end without being interruptible, keeping the interrupt status. */
    private static void joinQuietly(Thread t) {
        boolean interrupted = false;
        while (true) {
            try {
                t.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
