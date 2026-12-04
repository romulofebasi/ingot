package br.com.febasi.ingot.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Signing keys made for a test and tags signed with them in a {@link GitFixture} (ADR-0022).
 * SSH keys come from {@code ssh-keygen}, OpenPGP keys from {@code gpg} in a GnuPG home of their
 * own; nothing reads or changes the user's keys. {@link #sshAvailable()} and
 * {@link #gpgAvailable()} let a test skip where the tool is missing; CI has both.
 */
public final class SigningKeys implements AutoCloseable {
    private final Path dir;
    private Path gnupg;
    private Path gpgWrapper;

    private SigningKeys(Path dir) {
        this.dir = dir;
    }

    /** Keys written under {@code dir}. */
    public static SigningKeys in(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new SigningKeys(dir);
    }

    public static boolean sshAvailable() {
        return runs("ssh-keygen", "-V") || runs("ssh-keygen", "-?");
    }

    public static boolean gpgAvailable() {
        return runs("gpg", "--version");
    }

    /** An SSH signing key. */
    public record SshKey(Path privateKey, String publicLine, String fingerprint) {}

    /** An OpenPGP signing key: its fingerprint and its armored public key. */
    public record GpgKey(String fingerprint, String armored) {}

    /** A new Ed25519 SSH key named {@code name}. */
    public SshKey ssh(String name) {
        Path key = dir.resolve("ssh-" + name);
        run(null, "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-C", name + "@example.invalid", "-f", key.toString());
        try {
            String pub = Files.readString(Path.of(key + ".pub"), StandardCharsets.UTF_8).strip();
            String fpr = run(null, "ssh-keygen", "-l", "-E", "sha256", "-f", key + ".pub").split(" ")[1];
            return new SshKey(key, pub, fpr);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A new Ed25519 OpenPGP signing key for {@code name}, without a passphrase. */
    public GpgKey gpg(String name) {
        Path home = gnupg();
        run(home, "gpg", "--batch", "--pinentry-mode", "loopback", "--passphrase", "", "--quick-gen-key",
                name + " <" + name + "@example.invalid>", "ed25519", "sign", "never");
        String fpr = null;
        for (String line : run(home, "gpg", "--batch", "--with-colons", "--list-keys", name + "@example.invalid").split("\n")) {
            if (line.startsWith("fpr:")) {
                fpr = line.split(":")[9];
                break;
            }
        }
        String armored = run(home, "gpg", "--batch", "--armor", "--export", fpr);
        return new GpgKey(fpr, armored);
    }

    /** Creates the tag {@code name} at HEAD of {@code repo}, signed with {@code key}. */
    public void signTag(GitFixture repo, String name, SshKey key) {
        repo.git("-c", "gpg.format=ssh", "-c", "user.signingkey=" + key.privateKey(), "tag", "-s", name, "-m", "release " + name);
    }

    /** Creates the tag {@code name} at HEAD of {@code repo}, signed with {@code key}, with {@code message} kept verbatim. */
    public void signTag(GitFixture repo, String name, SshKey key, String message) {
        repo.git("-c", "gpg.format=ssh", "-c", "user.signingkey=" + key.privateKey(), "tag", "-s", "--cleanup=verbatim", name, "-m",
                message);
    }

    /** Creates the tag {@code name} at HEAD of {@code repo}, signed with {@code key}. */
    public void signTag(GitFixture repo, String name, GpgKey key) {
        repo.git("-c", "gpg.format=openpgp", "-c", "gpg.program=" + gpgWrapper(), "-c", "user.signingkey=" + key.fingerprint(), "tag",
                "-s", name, "-m", "release " + name);
    }

    /**
     * The GnuPG home of these keys, created in the system temporary directory: gpg-agent's
     * socket path must stay short, which a nested test directory may not.
     */
    private Path gnupg() {
        if (gnupg == null) {
            try {
                gnupg = Files.createTempDirectory("ig", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return gnupg;
    }

    private Path gpgWrapper() {
        if (gpgWrapper == null) {
            gpgWrapper = dir.resolve("gpg-for-tests");
            try {
                Files.writeString(gpgWrapper, "#!/bin/sh\nGNUPGHOME='" + gnupg() + "' exec gpg \"$@\"\n", StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            if (!gpgWrapper.toFile().setExecutable(true)) {
                throw new IllegalStateException("cannot make " + gpgWrapper + " executable");
            }
        }
        return gpgWrapper;
    }

    /** Stops the gpg-agent of these keys and deletes their GnuPG home. */
    @Override
    public void close() {
        if (gnupg == null) {
            return;
        }
        try {
            run(gnupg, "gpgconf", "--kill", "all");
        } catch (RuntimeException ignored) {
            // No agent was started.
        }
        try (Stream<Path> walk = Files.walk(gnupg)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // Left in the temporary directory.
        }
    }

    private static boolean runs(String... command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            p.waitFor();
            return true;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String run(Path gnupgHome, String... command) {
        ProcessBuilder pb = new ProcessBuilder(new ArrayList<>(List.of(command))).redirectErrorStream(false);
        Map<String, String> env = pb.environment();
        if (gnupgHome != null) {
            env.put("GNUPGHOME", gnupgHome.toString());
        }
        try {
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0) {
                throw new IllegalStateException(String.join(" ", command) + " failed: " + out + err);
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
