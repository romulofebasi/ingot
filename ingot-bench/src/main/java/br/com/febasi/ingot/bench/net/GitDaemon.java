package br.com.febasi.ingot.bench.net;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * {@code git daemon} serving every repository under a directory on a loopback port, read
 * only and without authentication. It is the git server of the scenarios; nothing listens
 * outside 127.0.0.1.
 *
 * <p>This is the one place the benchmarks start git without {@code GitRunner}: the daemon
 * runs until {@link #close}, and {@code GitRunner} waits for git to exit. No credential is
 * involved.
 */
public final class GitDaemon implements AutoCloseable {
    private final Process process;
    private final int port;

    private GitDaemon(Process process, int port) {
        this.process = process;
        this.port = port;
    }

    public static GitDaemon start(Path baseDir, Path log) throws IOException {
        int port;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = probe.getLocalPort();
        }
        Process p = new ProcessBuilder(List.of("git", "daemon", "--reuseaddr", "--listen=127.0.0.1", "--port=" + port,
                "--base-path=" + baseDir, "--export-all", "--informative-errors", "--max-connections=64", baseDir.toString()))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        GitDaemon daemon = new GitDaemon(p, port);
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (!p.isAlive()) {
                throw new IOException("git daemon exited with " + p.exitValue() + "; see " + log);
            }
            try (Socket s = new Socket()) {
                s.connect(daemon.address(), 200);
                return daemon;
            } catch (IOException notYet) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    daemon.close();
                    throw new IOException("interrupted while starting git daemon", e);
                }
            }
        }
        daemon.close();
        throw new IOException("git daemon did not accept connections within 10 s; see " + log);
    }

    public InetSocketAddress address() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
    }

    public int port() {
        return port;
    }

    @Override
    public void close() {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
