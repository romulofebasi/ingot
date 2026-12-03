package br.com.febasi.ingot.sbom;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PomLicensesTest {
    @TempDir
    Path tmp;

    private static License.Declared d(String name, String url) {
        return new License.Declared(name, url);
    }

    private static String spdx(License.Declared... declared) {
        License l = PomLicenses.normalize(List.of(declared));
        return l.status() == License.Status.SPDX ? l.spdx() : l.status().label();
    }

    @Test
    void namesAndUrlsBecomeSpdxIdentifiersOnlyWhenUnambiguous() {
        assertEquals("Apache-2.0", spdx(d("The Apache Software License, Version 2.0", "")));
        assertEquals("Apache-2.0", spdx(d("Apache License 2.0", "")), "the SPDX full name");
        assertEquals("Apache-2.0", spdx(d("", "https://www.apache.org/licenses/LICENSE-2.0.txt")));
        assertEquals("MIT", spdx(d("MIT", "")), "already an identifier");
        assertEquals("EPL-2.0", spdx(d("Eclipse Public License - v 2.0", "")));
        assertEquals("BSD-3-Clause", spdx(d("Eclipse Distribution License - v 1.0", "")));
        assertEquals("GPL-2.0-only WITH Classpath-exception-2.0", spdx(d("GPL2 w/ CPE", "")));
        assertEquals("unknown", spdx(d("BSD", "")), "which BSD is not said");
        assertEquals("unknown", spdx(d("Some Custom License", "https://example.com/license")));
    }

    @Test
    void severalLicensesAreAChoice() {
        assertEquals("EPL-1.0 OR LGPL-2.1-only", spdx(d("Eclipse Public License - v 1.0", ""), d("LGPL-2.1-only", "")));
        assertEquals("unknown", spdx(d("MIT", ""), d("Mystery", "")), "one unknown makes the whole unknown");
    }

    private void pom(Path repo, String g, String a, String v, String body) throws Exception {
        Path dir = repo.resolve(g.replace('.', '/')).resolve(a).resolve(v);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(a + "-" + v + ".pom"), "<?xml version=\"1.0\"?>\n<!-- a comment <licenses> -->\n"
                + "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">" + body + "</project>\n");
    }

    @Test
    void readsLocalRepositoriesAndInheritsFromTheParent() throws Exception {
        Path first = tmp.resolve("ingot");
        Path second = tmp.resolve("m2");
        pom(first, "com.example", "child", "1.0", "<parent><groupId>com.example</groupId><artifactId>parent</artifactId>"
                + "<version>2</version></parent>");
        pom(second, "com.example", "parent", "2", "<licenses><license><name>MIT &amp; nothing else</name></license>"
                + "<license><name><![CDATA[Apache License, Version 2.0]]></name></license></licenses>");
        pom(second, "com.example", "plain", "1.0", "<licenses><license><name>MIT License</name></license></licenses>");
        PomLicenses poms = new PomLicenses(List.of(first, second), null);
        assertEquals("MIT", poms.find("com.example", "plain", "1.0").spdx());
        License child = poms.find("com.example", "child", "1.0");
        assertEquals(License.Status.UNKNOWN, child.status());
        assertEquals(List.of(d("MIT & nothing else", ""), d("Apache License, Version 2.0", "")), child.declared());
        assertEquals("the POM is not in a local repository", poms.find("com.example", "missing", "1.0").note());
        assertEquals(License.Status.NONE, poms.find("../../etc", "passwd", "1").status(), "never a path outside a repository");
    }

    @Test
    void aDoctypeIsSkippedNotProcessed() throws Exception {
        Path repo = tmp.resolve("repo");
        Path dir = repo.resolve("com/example/x/1.0");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("x-1.0.pom"), "<?xml version=\"1.0\"?>\n<!DOCTYPE project [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>\n"
                + "<project><licenses><license><name>&e;</name></license><license><name>MIT</name></license></licenses></project>");
        License l = new PomLicenses(List.of(repo), null).find("com.example", "x", "1.0");
        assertEquals(List.of(d("&e;", ""), d("MIT", "")), l.declared());
    }

    @Test
    void gradleModuleCacheIsSearchedToo() throws Exception {
        Path cache = tmp.resolve("files-2.1");
        Path dir = cache.resolve("com.example/y/1.0/0123abcd");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("y-1.0.pom"), "<project><licenses><license><name>Apache-2.0</name></license></licenses></project>");
        assertEquals("Apache-2.0", new PomLicenses(List.of(), cache).find("com.example", "y", "1.0").spdx());
    }
}
