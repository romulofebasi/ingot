package br.com.febasi.ingot.cli;

import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.resolve.Explanation;
import br.com.febasi.ingot.resolve.Explanation.Requirement;
import br.com.febasi.ingot.resolve.ResolvedPackage;
import java.io.PrintStream;
import java.util.List;
import java.util.Map;

/** The text of {@code ingot why} and {@code ingot why-not} (docs/why.md). JSON comes from {@link Explanation} itself. */
final class WhyReport {
    private WhyReport() {}

    /** A note on stderr when the lock does not record the build list explained. */
    static void lockNote(Explanation.LockState lock, PrintStream err) {
        if (lock == Explanation.LockState.STALE) {
            err.println("note: " + Lockfile.FILE_NAME + " does not match the manifests; this explains them as they are now."
                    + " Run `ingot lock` to record it.");
        } else if (lock == Explanation.LockState.ABSENT) {
            err.println("note: there is no " + Lockfile.FILE_NAME + "; this explains the manifests as they are now.");
        }
    }

    static void why(Explanation.Why w, PrintStream out) {
        switch (w.status()) {
            case ABSENT -> {
                out.println("nothing in the build list requires " + w.path());
                return;
            }
            case MEMBER -> {
                out.println(w.path() + " is a member of this workspace: it is built from the workspace, never selected from git"
                        + " (docs/manifest.md#workspace)");
                list("required by", w.others(), out);
                return;
            }
            case PROCESSOR -> {
                out.println(w.path() + " is an annotation processor: processors are resolved apart from the build list and take"
                        + " no part in selection (docs/manifest.md#annotation-processors)");
                return;
            }
            case MAVEN -> {
                out.println(w.path() + " is handed to Gradle or Maven, which choose its version; no package of the build list"
                        + " provides it");
                list("required by", w.others(), out);
                return;
            }
            case PROVIDED -> {
                out.println(w.path() + " is replaced by " + w.providedBy() + " " + w.version() + ", which provides it");
                list("replaced requirements", w.others(), out);
                out.println();
                out.println(w.providedBy() + " " + w.version() + " is selected:");
                tree(w.chain(), out);
                return;
            }
            case PINNED -> {
                out.println(w.path() + " rev " + w.commit());
                out.println("pinned by a root rev requirement, which overrides every other requirement on it");
            }
            case SELECTED -> {
                out.println(w.path() + " " + w.version() + " (" + w.commit().substring(0, 7) + ")");
                out.println("selected by MVS: the highest version any requirement names");
            }
        }
        out.println();
        tree(w.chain(), out);
        if (!w.others().isEmpty()) {
            out.println();
            list(w.status() == Explanation.Status.PINNED ? "overridden" : "also required, met by " + w.version(), w.others(), out);
        }
        for (Map.Entry<String, List<Requirement>> r : w.replaces().entrySet()) {
            out.println();
            list("provides maven:" + r.getKey() + ", replacing", r.getValue(), out);
        }
    }

    /** The chain as a tree from the root; each line is the package and the version the line above requires. */
    private static void tree(List<Requirement> chain, PrintStream out) {
        if (chain.isEmpty()) {
            return;
        }
        Requirement first = chain.getFirst();
        out.println(first.by() == Explanation.By.MEMBER ? "member " + first.from() : "root");
        String indent = "";
        for (int i = 0; i < chain.size(); i++) {
            Requirement r = chain.get(i);
            boolean superseded = i + 1 < chain.size() && !chain.get(i + 1).fromSelected();
            String mark = switch (r.effect()) {
                case DECISIVE -> "  <- decisive";
                case PIN -> "  <- pin";
                default -> "";
            };
            out.println(indent + "└── " + r.path() + " " + r.requirement() + kind(r) + (superseded ? " (superseded)" : "")
                    + (r.file() == null ? "" : "  " + r.location()) + (i == chain.size() - 1 ? mark : ""));
            indent += "    ";
        }
    }

    private static void list(String title, List<Requirement> requirements, PrintStream out) {
        if (requirements.isEmpty()) {
            return;
        }
        out.println(title + ":");
        for (Requirement r : requirements) {
            out.println("  " + line(r));
        }
    }

    /** {@code 1.2.0 by example.com/acme/b 1.0.0  b@0123456789ab/ingot.toml:5}. */
    private static String line(Requirement r) {
        String by = switch (r.by()) {
            case ROOT -> "the root";
            case MEMBER -> "member " + r.from();
            case PACKAGE -> r.from() + " " + r.fromVersion() + (r.fromSelected() ? "" : " (superseded)");
        };
        return r.requirement() + kind(r) + " by " + by + (r.file() == null ? "" : "  " + r.location())
                + (r.effect() == Explanation.Effect.DECISIVE ? "  <- decisive" : "");
    }

    private static String kind(Requirement r) {
        return r.kind().equals("compile") ? "" : " [" + r.kind() + "]";
    }

    static void whyNot(Explanation.WhyNot n, PrintStream out) {
        String path = n.path();
        String v = n.version().toString();
        switch (n.reason()) {
            case ABSENT -> {
                out.println("nothing in the build list requires " + path);
                return;
            }
            case MEMBER -> {
                out.println(path + " is a member of this workspace: it is built from the workspace, never selected from git");
                return;
            }
            case SELECTED -> {
                out.println(path + " " + v + " is selected; `ingot why " + path + "` shows the chain that requires it");
                return;
            }
            default -> out.println(path + " " + v + " is not selected; " + selected(n) + " is");
        }
        switch (n.reason()) {
            case PINNED -> {
                out.println("pinned: a root rev requirement fixes the commit and overrides every other requirement:");
                n.blocking().forEach(r -> out.println("  " + line(r)));
                out.println("To select " + v + ", replace rev with version = \"" + v + "\".");
            }
            case BELOW -> {
                out.println("below: MVS selects the highest version any requirement names, and these ask for more than " + v + ":");
                n.blocking().forEach(r -> out.println("  " + line(r)));
                out.println("A lower version is never selected while any of them stands.");
            }
            case MAJOR -> {
                long major = n.version().major();
                out.println("major: MVS never crosses a major version, and every requirement on " + path + " names major "
                        + selectedMajor(n) + ":");
                n.blocking().forEach(r -> out.println("  " + line(r)));
                out.println("To select " + v + ", each of them must move to major " + major + " (a new major is a new API): "
                        + (n.direct() ? "`ingot update " + path + " " + v + "` for the root's, " : "")
                        + "a release that requires major " + major + " for each package's.");
            }
            case PRERELEASE -> out.println("prerelease: a pre-release is selected only when a manifest requires it exactly, and"
                    + " none does" + (n.direct() ? "; `ingot update " + path + " " + v + "` would." : "."));
            case NO_TAG -> out.println("no-tag: there is no tag " + n.tag().name() + " " + source(n.tag())
                    + (n.tag().source().equals("host") ? "." : "; --refresh asks the host."));
            case ABOVE -> {
                out.println("above: nothing requires it, and MVS never selects a version nobody asked for.");
                out.println(n.direct() ? "`ingot update " + path + " " + v + "` would."
                        : path + " is an indirect dependency: raise the package that requires it, or add it to [dependencies]"
                        + " and run `ingot update " + path + " " + v + "`.");
            }
            default -> {
                // Handled above.
            }
        }
        if (n.tag() != null && n.reason() != Explanation.Reason.NO_TAG) {
            out.println("tag " + n.tag().name() + ": " + switch (n.tag().state()) {
                case PRESENT -> "present " + source(n.tag());
                case ABSENT -> "absent " + source(n.tag()) + (n.tag().source().equals("host") ? "" : "; --refresh asks the host");
                case UNKNOWN -> "unknown offline; --refresh asks the host";
            });
        }
    }

    private static String selected(Explanation.WhyNot n) {
        return ResolvedPackage.REVISION.equals(n.selected()) ? "a rev pin" : n.selected();
    }

    private static long selectedMajor(Explanation.WhyNot n) {
        return br.com.febasi.ingot.version.Version.parse(n.selected()).major();
    }

    private static String source(Explanation.Tag t) {
        return switch (t.source()) {
            case "host" -> "on the host (read now)";
            case "freshness" -> "on the host as of " + t.read() + " (freshness record)";
            case "mirror" -> "in the local mirror as last fetched";
            default -> "";
        };
    }
}
