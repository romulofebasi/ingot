package br.com.febasi.ingot.cli;

import br.com.febasi.ingot.freshness.Freshness;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import java.io.PrintStream;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The output of {@code ingot outdated}: a table for people and {@code ingot.outdated/1} JSON
 * for tools (schemas/ingot.outdated-1.schema.json, docs/freshness.md).
 */
final class OutdatedReport {
    static final String SCHEMA = "ingot.outdated/1";

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final List<Freshness.Report> reports;
    private final Instant checked;

    OutdatedReport(List<Freshness.Report> reports, Instant checked) {
        this.reports = List.copyOf(reports);
        this.checked = checked;
    }

    /**
     * Direct dependencies with a newer release, compatible or of a higher major. A {@code rev}
     * pin is a deliberate choice: its newest release is shown but not counted.
     */
    int updates() {
        return (int) reports.stream().filter(r -> counted(r) && (r.compatible() != null || r.latest() != null)).count();
    }

    private int compatible() {
        return (int) reports.stream().filter(r -> counted(r) && r.compatible() != null).count();
    }

    private int major() {
        return (int) reports.stream().filter(r -> counted(r) && r.latest() != null).count();
    }

    private static boolean counted(Freshness.Report r) {
        return r.direct() && r.error() == null && !r.locked().version().equals(ResolvedPackage.REVISION);
    }

    private int drift(Freshness.Drift kind) {
        return (int) reports.stream().filter(r -> r.drift() == kind).count();
    }

    private int errors() {
        return (int) reports.stream().filter(r -> r.error() != null).count();
    }

    /** A tag moved or deleted, or a host that could not be read: the command fails. */
    boolean failed() {
        return errors() > 0 || drift(Freshness.Drift.MOVED) > 0 || drift(Freshness.Drift.DELETED) > 0;
    }

    Map<String, Object> json() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("schema", SCHEMA);
        doc.put("checked", checked.toString());
        List<Object> packages = new ArrayList<>();
        for (Freshness.Report r : reports) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("path", r.path());
            p.put("source", r.source());
            p.put("direct", r.direct());
            p.put("requirement", r.requirement());
            Map<String, Object> locked = new LinkedHashMap<>();
            locked.put("version", r.locked().version());
            locked.put("tag", r.locked().tag().isEmpty() ? null : r.locked().tag());
            locked.put("commit", r.locked().commit());
            locked.put("date", date(r.lockedDate()));
            p.put("locked", locked);
            p.put("compatible", release(r.compatible()));
            p.put("latest", release(r.latest()));
            if (r.drift() == null) {
                p.put("drift", null);
            } else {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("kind", r.drift() == Freshness.Drift.MOVED ? "moved" : "deleted");
                d.put("tag", r.locked().tag());
                d.put("locked", r.locked().commit());
                d.put("host", r.hostCommit());
                p.put("drift", d);
            }
            p.put("error", r.error());
            packages.add(p);
        }
        doc.put("packages", packages);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("packages", reports.size());
        summary.put("updates", updates());
        summary.put("compatible", compatible());
        summary.put("major", major());
        summary.put("moved", drift(Freshness.Drift.MOVED));
        summary.put("deleted", drift(Freshness.Drift.DELETED));
        summary.put("errors", errors());
        doc.put("summary", summary);
        return doc;
    }

    private static Map<String, Object> release(Freshness.Release r) {
        if (r == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", r.version().toString());
        m.put("tag", r.tag());
        m.put("commit", r.commit());
        m.put("date", date(r.date()));
        return m;
    }

    private static String date(Instant at) {
        return at == null ? null : at.toString();
    }

    void text(PrintStream out, double seconds) {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[] {"package", "locked", "compatible", "latest", ""});
        for (Freshness.Report r : reports) {
            String note = r.direct() ? "" : "indirect";
            if (r.error() != null) {
                note = "host not read";
            } else if (r.drift() == Freshness.Drift.MOVED) {
                note = "tag " + r.locked().tag() + " moved";
            } else if (r.drift() == Freshness.Drift.DELETED) {
                note = "tag " + r.locked().tag() + " deleted";
            }
            rows.add(new String[] {r.path(), cell(r.locked().version(), r.lockedDate()), r.error() != null ? "?" : cell(r.compatible()),
                    r.error() != null ? "?" : cell(r.latest()), note});
        }
        int[] width = new int[4];
        for (String[] row : rows) {
            for (int i = 0; i < width.length; i++) {
                width[i] = Math.max(width[i], row[i].length());
            }
        }
        for (String[] row : rows) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < width.length; i++) {
                sb.append(row[i]).append(" ".repeat(width[i] - row[i].length() + 2));
            }
            sb.append(row[4]);
            out.println(sb.toString().stripTrailing());
        }
        List<String> problems = new ArrayList<>();
        for (Freshness.Report r : reports) {
            if (r.error() != null) {
                problems.add(r.error());
            } else if (r.drift() == Freshness.Drift.MOVED) {
                problems.add("tag " + r.locked().tag() + " of " + r.path() + " moved: " + Lockfile.FILE_NAME + " has commit "
                        + r.locked().commit() + ", the host now has " + r.hostCommit() + ". If the new commit is legitimate,"
                        + " delete that [[package]] entry from " + Lockfile.FILE_NAME + " and run `ingot lock`, so the change"
                        + " is visible in review.");
            } else if (r.drift() == Freshness.Drift.DELETED) {
                problems.add("tag " + r.locked().tag() + " of " + r.path() + " was deleted on its host: the cache still serves"
                        + " the locked commit, but a fresh checkout cannot resolve it. Move to another release with"
                        + " `ingot update`, or ask the maintainers to restore the tag.");
            }
        }
        if (!problems.isEmpty()) {
            out.println();
            problems.forEach(p -> out.println("error: " + p));
        }
        out.println();
        List<String> parts = new ArrayList<>();
        if (compatible() > 0) {
            parts.add(compatible() + (compatible() == 1 ? " compatible update" : " compatible updates"));
        }
        if (major() > 0) {
            parts.add(major() + (major() == 1 ? " new major version" : " new major versions"));
        }
        int moved = drift(Freshness.Drift.MOVED);
        int deleted = drift(Freshness.Drift.DELETED);
        if (moved > 0) {
            parts.add(moved + (moved == 1 ? " moved tag" : " moved tags"));
        }
        if (deleted > 0) {
            parts.add(deleted + (deleted == 1 ? " deleted tag" : " deleted tags"));
        }
        if (errors() > 0) {
            parts.add(errors() + (errors() == 1 ? " host not read" : " hosts not read"));
        }
        heldBack().ifPresent(r -> out.println("`ingot why-not <path> <version>` explains what holds a package back, for example"
                + " `ingot why-not " + r.path() + " " + (r.compatible() != null ? r.compatible() : r.latest()).version() + "`"));
        String head = reports.size() + (reports.size() == 1 ? " package" : " packages");
        out.printf(Locale.ROOT, "%s checked in %.1fs: %s%n", head, seconds,
                parts.isEmpty() ? "up to date with the hosts" : String.join(", ", parts) + (compatible() + major() > 0
                        ? " (direct dependencies; `ingot update <path>` applies one)" : ""));
    }

    /**
     * A package with a newer release that the build list does not select, for the pointer to
     * {@code ingot why-not} (docs/why.md): an indirect one first, whose requirement is in another
     * package's manifest, then any. A {@code rev} pin is never held back by a requirement.
     */
    private java.util.Optional<Freshness.Report> heldBack() {
        List<Freshness.Report> newer = reports.stream().filter(r -> r.error() == null && (r.compatible() != null || r.latest() != null)
                && !r.locked().version().equals(ResolvedPackage.REVISION)).toList();
        return newer.stream().filter(r -> !r.direct()).findFirst().or(() -> newer.stream().findFirst());
    }

    private static String cell(Freshness.Release r) {
        return r == null ? "-" : cell(r.version().toString(), r.date());
    }

    private static String cell(String version, Instant date) {
        return date == null ? version : version + " (" + DAY.format(date) + ")";
    }
}
