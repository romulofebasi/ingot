package br.com.febasi.ingot;

import br.com.febasi.ingot.lock.LockEntry;
import br.com.febasi.ingot.lock.Lockfile;
import br.com.febasi.ingot.output.Output;
import br.com.febasi.ingot.output.OutputCache;
import br.com.febasi.ingot.output.Prebuilt;
import br.com.febasi.ingot.prebuilt.ReleaseAssets;
import br.com.febasi.ingot.source.SignedTag;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The prebuilt jars a build may use instead of compiling (ING-19, ADR-0027, docs/prebuilt.md),
 * for {@link OutputCache#prebuilt}. Created by {@link Workspace#prebuilts} only when the root opted
 * in. An asset is used only when its statement is in ingot.lock, it is eligible for the output
 * this build would compile, the tag object in the local mirror is verified again now and states
 * exactly what the lock records, signed by the recorded signer, and the downloaded bytes have the
 * stated SHA-256. Anything else compiles the package from source; a failed check is reported.
 */
public final class Prebuilts implements OutputCache.PrebuiltJars {
    private final Lockfile lock;
    private final Function<LockEntry, Optional<SignedTag>> signedTags;
    private final Predicate<LockEntry> trusted;
    private final ReleaseAssets assets;
    private final Consumer<String> warnings;

    /**
     * @param signedTags the message of a locked package's tag, verified in the call against the
     *     package's trust rule, from the local mirror
     * @param trusted whether the package's trust rule still trusts the signer the lock records
     */
    Prebuilts(Lockfile lock, Function<LockEntry, Optional<SignedTag>> signedTags, Predicate<LockEntry> trusted, ReleaseAssets assets,
            Consumer<String> warnings) {
        this.lock = lock;
        this.signedTags = signedTags;
        this.trusted = trusted;
        this.assets = assets;
        this.warnings = warnings;
    }

    @Override
    public Optional<String> approved(Output o) {
        return lock.find(o.path()).filter(e -> !e.prebuilt().isEmpty() && !e.signer().isEmpty() && !e.tag().isEmpty()
                && e.version().equals(o.version()) && e.commit().equals(o.commit()) && trusted.test(e)).map(LockEntry::prebuilt);
    }

    @Override
    public Optional<Prebuilt.Jars> jars(Output o, Map<String, Output> plan) {
        Optional<LockEntry> found = lock.find(o.path());
        if (found.isEmpty() || found.get().prebuilt().isEmpty()) {
            return Optional.empty();
        }
        LockEntry e = found.get();
        String what = o.path() + " " + o.version();
        try {
            if (!e.version().equals(o.version()) || !e.commit().equals(o.commit()) || e.signer().isEmpty() || e.tag().isEmpty()) {
                return Optional.empty();
            }
            Prebuilt.Statement locked = Prebuilt.Statement.of(e).orElseThrow();
            Optional<String> ineligible = Prebuilt.ineligible(locked, o, plan);
            if (ineligible.isPresent()) {
                // Expected when this build selects other versions; `ingot lock` says so once (ADR-0027).
                return Optional.empty();
            }
            Optional<SignedTag> tag = signedTags.apply(e);
            if (tag.isEmpty() || !tag.get().signer().equals(e.signer())) {
                return refuse(what, "tag " + e.tag() + " could not be verified again from the local git cache as signed by "
                        + e.signer());
            }
            List<Prebuilt.Statement> stated = Prebuilt.statements(tag.get().message()).stream()
                    .filter(s -> s.path().equals(e.path()) && s.version().equals(e.version())).toList();
            if (stated.size() != 1 || !stated.getFirst().equals(locked)) {
                return refuse(what, "the signed tag " + e.tag() + " does not state the prebuilt jar " + Lockfile.FILE_NAME + " records");
            }
            Optional<byte[]> jar = download(e, Prebuilt.jarName(e.path(), e.version()), locked.jar(), what);
            if (jar.isEmpty()) {
                return Optional.empty();
            }
            Optional<byte[]> sources = download(e, Prebuilt.sourcesName(e.path(), e.version()), locked.sources(), what);
            if (sources.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new Prebuilt.Jars(jar.get(), sources.get()));
        } catch (IngotException | IllegalArgumentException failure) {
            return refuse(what, failure.getMessage());
        }
    }

    private Optional<byte[]> download(LockEntry e, String asset, String expected, String what) {
        Optional<byte[]> bytes = assets.fetch(e.source(), e.tag(), asset, Prebuilt.MAX_BYTES);
        if (bytes.isEmpty()) {
            warnings.accept("prebuilt: " + what + " is compiled from source: its release " + e.tag() + " has no asset " + asset
                    + " that Ingot can download");
            return Optional.empty();
        }
        String actual = Prebuilt.sha256(bytes.get());
        if (!actual.equals(expected)) {
            refuse(what, "the asset " + asset + " has " + actual + ", and the signed tag states " + expected);
            return Optional.empty();
        }
        return bytes;
    }

    private Optional<Prebuilt.Jars> refuse(String what, String why) {
        warnings.accept("prebuilt: " + what + " is compiled from source: " + why + " (docs/prebuilt.md)");
        return Optional.empty();
    }
}
