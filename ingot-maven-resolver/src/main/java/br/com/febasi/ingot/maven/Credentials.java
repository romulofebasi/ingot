package br.com.febasi.ingot.maven;

import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.toml.TomlException;
import br.com.febasi.ingot.toml.TomlParser;
import br.com.febasi.ingot.toml.TomlTable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Repository credentials (docs/maven-artifacts.md#credentials). They never come from
 * {@code ingot.toml} or {@code ingot.lock} and never appear in a process argument or a
 * message. Sources, the first that has the repository wins:
 *
 * <ol>
 *   <li>{@code INGOT_MAVEN_<ID>_USERNAME} and {@code INGOT_MAVEN_<ID>_PASSWORD}, where
 *       {@code <ID>} is the repository id in upper case with every other character than a
 *       letter or a digit replaced by {@code _};
 *   <li>a table named by the id in {@code $INGOT_HOME/maven/credentials.toml}, with
 *       {@code username} and {@code password}. The file must not be readable by other users.
 * </ol>
 *
 * <p>{@code ~/.m2/settings.xml} is never read.
 */
final class Credentials {
    static final String FILE = "credentials.toml";

    /** A user name and password. {@link #toString()} never shows the password. */
    record Login(String username, String password) {
        @Override
        public String toString() {
            return "Login[" + username + "]";
        }
    }

    private final Map<String, String> env;
    private final Path file;
    private TomlTable table;

    Credentials(Map<String, String> env, Path mavenHome) {
        this.env = Map.copyOf(env);
        this.file = mavenHome.resolve(FILE);
    }

    static String variable(String id, String field) {
        StringBuilder sb = new StringBuilder("INGOT_MAVEN_");
        for (char c : id.toUpperCase(Locale.ROOT).toCharArray()) {
            sb.append((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ? c : '_');
        }
        return sb.append('_').append(field).toString();
    }

    Optional<Login> find(String id) {
        String user = env.get(variable(id, "USERNAME"));
        String password = env.get(variable(id, "PASSWORD"));
        if (user != null || password != null) {
            if (user == null || password == null) {
                throw new IngotException("set both " + variable(id, "USERNAME") + " and " + variable(id, "PASSWORD")
                        + " for maven repository \"" + id + "\", or neither");
            }
            return Optional.of(new Login(user, password));
        }
        TomlTable t = table();
        if (t == null || t.entry(id) == null) {
            return Optional.empty();
        }
        if (!(t.get(id) instanceof TomlTable entry) || !(entry.get("username") instanceof String u)
                || !(entry.get("password") instanceof String p)) {
            throw new IngotException(file + ": [" + id + "] needs username and password strings");
        }
        for (String k : entry.keys()) {
            if (!k.equals("username") && !k.equals("password")) {
                throw new IngotException(file + ": unknown key \"" + k + "\" in [" + id + "] (expected password, username)");
            }
        }
        return Optional.of(new Login(u, p));
    }

    private TomlTable table() {
        if (table != null || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return table;
        }
        try {
            BasicFileAttributes before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile()) {
                throw new IngotException(file + " is not a regular file; credentials are read from a regular file owned by you");
            }
            PosixFileAttributeView posix = Files.getFileAttributeView(file, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (posix != null) {
                PosixFileAttributes attributes = posix.readAttributes();
                String owner = attributes.owner().getName();
                String user = System.getProperty("user.name");
                if (!owner.equals(user)) {
                    throw new IngotException(file + " is owned by " + owner + ", not by " + user
                            + "; credentials are read from a regular file owned by you");
                }
                Set<PosixFilePermission> perms = attributes.permissions();
                if (perms.stream().anyMatch(p -> p.name().startsWith("GROUP_") || p.name().startsWith("OTHERS_"))) {
                    throw new IngotException(file + " can be read by other users; it holds credentials, so make it private: chmod 600 " + file);
                }
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            // What was checked is what was read: a file swapped between the check and the read fails.
            if (!after.isRegularFile() || !Objects.equals(before.fileKey(), after.fileKey())
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
                throw new IngotException(file + " changed while it was read; run again");
            }
            try {
                table = TomlParser.parse(file.toString(), text);
            } catch (TomlException e) {
                // The parser quotes the offending text, which may be a password.
                throw new IngotException(file + " is not valid TOML at " + e.position().line() + ":" + e.position().column());
            }
            return table;
        } catch (IOException e) {
            throw new IngotException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }
}
