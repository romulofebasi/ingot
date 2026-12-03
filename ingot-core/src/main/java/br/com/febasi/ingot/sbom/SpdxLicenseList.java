package br.com.febasi.ingot.sbom;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The SPDX License List that Ingot ships ({@code spdx-licenses.tsv}, docs/sbom.md#licenses):
 * license and exception identifiers with their full names, matched case-insensitively as the
 * SPDX specification requires, and returned in their canonical spelling.
 */
public final class SpdxLicenseList {
    private static final String RESOURCE = "spdx-licenses.tsv";

    private final String version;
    private final Map<String, String> licenses;
    private final Map<String, String> exceptions;
    private final Map<String, String> names;

    private SpdxLicenseList(String version, Map<String, String> licenses, Map<String, String> exceptions, Map<String, String> names) {
        this.version = version;
        this.licenses = licenses;
        this.exceptions = exceptions;
        this.names = names;
    }

    private static final class Holder {
        static final SpdxLicenseList LIST = load();
    }

    /** The list on the class path. */
    public static SpdxLicenseList get() {
        return Holder.LIST;
    }

    /** The version of the SPDX License List, such as {@code 3.29.0}. */
    public String version() {
        return version;
    }

    /** The canonical spelling of a license identifier on the list, deprecated ones included. */
    public Optional<String> license(String id) {
        return Optional.ofNullable(licenses.get(id.toLowerCase(Locale.ROOT)));
    }

    /** The canonical spelling of an exception identifier on the list. */
    public Optional<String> exception(String id) {
        return Optional.ofNullable(exceptions.get(id.toLowerCase(Locale.ROOT)));
    }

    /**
     * The identifier whose full name is {@code name}, compared without case, surrounding
     * whitespace and a leading "The ". A name of a current license wins over a deprecated one.
     */
    public Optional<String> byName(String name) {
        return Optional.ofNullable(names.get(nameKey(name)));
    }

    static String nameKey(String name) {
        String n = name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return n.startsWith("the ") ? n.substring(4) : n;
    }

    private static SpdxLicenseList load() {
        InputStream in = SpdxLicenseList.class.getResourceAsStream(RESOURCE);
        if (in == null) {
            throw new IllegalStateException(RESOURCE + " is missing from the class path");
        }
        String version = "";
        Map<String, String> licenses = new HashMap<>();
        Map<String, String> exceptions = new HashMap<>();
        Map<String, String> current = new HashMap<>();
        Map<String, String> deprecated = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("# SPDX License List ")) {
                    version = line.substring("# SPDX License List ".length()).split(":", 2)[0].strip();
                }
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t", 3);
                String key = f[1].toLowerCase(Locale.ROOT);
                switch (f[0]) {
                    case "L" -> {
                        licenses.put(key, f[1]);
                        current.putIfAbsent(nameKey(f[2]), f[1]);
                    }
                    case "D" -> {
                        licenses.put(key, f[1]);
                        deprecated.putIfAbsent(nameKey(f[2]), f[1]);
                    }
                    case "E" -> exceptions.put(key, f[1]);
                    default -> throw new IllegalStateException(RESOURCE + " has an unknown row kind " + f[0]);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, String> names = new HashMap<>(deprecated);
        names.putAll(current);
        return new SpdxLicenseList(version, Map.copyOf(licenses), Map.copyOf(exceptions), Map.copyOf(names));
    }
}
