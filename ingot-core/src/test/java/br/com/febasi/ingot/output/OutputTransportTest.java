package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.CacheTransport;
import br.com.febasi.ingot.IngotException;
import br.com.febasi.ingot.Workspace;
import br.com.febasi.ingot.source.git.GitRunner;
import br.com.febasi.ingot.source.git.GitSource;
import br.com.febasi.ingot.testing.GitFixture;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.random.RandomGenerator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ING-33 security review: the reproducibility check never compiles against a jar from the cache.
 * Checking a package compiles the imported packages of its closure here as well and compares them.
 */
class OutputTransportTest {
    private static final String DECIMAL = "example.com/acme/decimal";
    private static final String MONEY = "example.com/acme/money";

    @TempDir
    Path tmp;

    @Test
    void aCheckOfOnePackageAlsoCompilesItsImportedClosureHere() throws Exception {
        Fixture f = fixture();

        OutputTransport.Imported i = f.importMoneyFirst(1);

        assertEquals(2, i.imported());
        assertEquals(2, i.checked(), "money was sampled, and decimal, which it compiles against, was compiled here too");
    }

    @Test
    void checkingAPackageComparesTheImportedPackagesItCompilesAgainst() throws Exception {
        Fixture f = fixture();
        // A dependency poisoned consistently, in a way that leaves its dependent's bytes unchanged.
        Path entry = f.cache().resolve("outputs").resolve(f.plan().get(DECIMAL).key());
        Path jar = entry.resolve(f.plan().get(DECIMAL).jar());
        byte[] before = Files.readAllBytes(jar);
        byte[] evil = withExtraEntry(before);
        Files.write(jar, evil);
        Path record = entry.resolve(OutputCache.RECORD);
        Files.writeString(record, Files.readString(record).replace(OutputCache.sha256(before), OutputCache.sha256(evil)));

        IngotException e = assertThrows(IngotException.class, () -> f.importMoneyFirst(1));

        assertTrue(e.getMessage().contains(DECIMAL), e.getMessage());
        assertFalse(Files.exists(f.ciHome().resolve(OutputCache.DIRECTORY).resolve(f.plan().get(MONEY).key())));
        assertFalse(Files.exists(f.ciHome().resolve(OutputCache.DIRECTORY).resolve(f.plan().get(DECIMAL).key())));
    }

    private record Fixture(Path cache, Map<String, Output> plan, Path ciHome, Workspace.LockResult here) {
        /** Sorted by path, then shuffled by a generator that always draws 0: the one package sampled is money. */
        OutputTransport.Imported importMoneyFirst(int checks) {
            RandomGenerator first = () -> 0L;
            return new OutputTransport(ciHome, JavaCompilation.compilerId(), w -> {}, first)
                    .importFrom(cache.resolve("outputs"), here.resolution(), here.sources(), checks);
        }
    }

    /** A worker home with both packages compiled and exported, and a clean CI home with the sources imported. */
    private Fixture fixture() throws Exception {
        GitFixture decimal = GitFixture.create(tmp.resolve("decimal"));
        decimal.manifest(GitFixture.compiledManifest("decimal"));
        decimal.file("src/main/java/com/acme/decimal/Decimal.java", "package com.acme.decimal; public class Decimal {}\n");
        decimal.commit("decimal");
        decimal.tag("v0.9.0");
        GitFixture money = GitFixture.create(tmp.resolve("money"));
        money.manifest(GitFixture.compiledManifest("money",
                "\"" + DECIMAL + "\" = { version = \"0.9.0\", git = \"" + decimal.url() + "\" }"));
        money.file("src/main/java/com/acme/money/Money.java",
                "package com.acme.money; public class Money { com.acme.decimal.Decimal d; }\n");
        money.commit("money");
        money.tag("v1.4.0");
        Path worker = tmp.resolve("worker");
        Files.createDirectories(worker);
        Files.writeString(worker.resolve("ingot.toml"), "[package]\nname = \"billing\"\n\n[dependencies]\n"
                + "\"" + MONEY + "\" = { version = \"1.4.0\", git = \"" + money.url() + "\" }\n");
        Path workerHome = tmp.resolve("worker-home");
        Workspace.LockResult r = new Workspace(worker, new GitSource(workerHome, new GitRunner(), w -> {})).lock(false, true);
        OutputCache outputs = new OutputCache(workerHome, w -> {});
        Map<String, Output> plan = outputs.plan(r.resolution(), r.sources());
        plan.values().forEach(o -> outputs.ensure(o, plan));
        Path cache = tmp.resolve("cache");
        new CacheTransport(new Workspace(worker, new GitSource(workerHome, new GitRunner(), w -> {})), w -> {})
                .export(cache, "t", false);

        Path ci = tmp.resolve("ci");
        Files.createDirectories(ci);
        Files.copy(worker.resolve("ingot.toml"), ci.resolve("ingot.toml"));
        Files.copy(worker.resolve("ingot.lock"), ci.resolve("ingot.lock"));
        Path ciHome = tmp.resolve("ci-home");
        Workspace ws = new Workspace(ci, new GitSource(ciHome, new GitRunner(), w -> {}));
        new CacheTransport(ws, w -> {}).importFrom(cache, false, 0);
        return new Fixture(cache, plan, ciHome, ws.lock(true, false));
    }

    private static byte[] withExtraEntry(byte[] jar) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(jar)); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                zip.putNextEntry(new ZipEntry(e.getName()));
                zip.write(in.readAllBytes());
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("com/acme/decimal/payload.bin"));
            zip.write(new byte[] {1, 2, 3});
            zip.closeEntry();
        }
        return out.toByteArray();
    }
}
