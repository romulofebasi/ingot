package br.com.febasi.ingot.output;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.febasi.ingot.IngotException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ING-111: which package trees Ingot's recipe can build, on real directories. */
class JavaSourcesTest {
    private static final String WHAT = "example.com/acme/lib 1.0.0";

    @TempDir
    Path dir;

    private void write(String file) throws IOException {
        Path p = dir.resolve(file);
        Files.createDirectories(p.getParent());
        Files.writeString(p, "x\n");
    }

    private String failure(boolean local) {
        return assertThrows(IngotException.class,
                () -> {
                    if (local) {
                        JavaSources.requireLocal(WHAT, dir);
                    } else {
                        JavaSources.require(WHAT, dir);
                    }
                }).getMessage();
    }

    @Test
    void javaInSrcMainJavaPassesWhateverElseIsThere() throws IOException {
        write("src/main/java/lib/Lib.java");
        write("src/main/kotlin/lib/Extra.kt");
        assertDoesNotThrow(() -> JavaSources.require(WHAT, dir));
    }

    @Test
    void resourcesOnlyPass() throws IOException {
        write("src/main/resources/messages.properties");
        write("README.md");
        assertDoesNotThrow(() -> JavaSources.require(WHAT, dir));
    }

    @Test
    void kotlinScalaAndGroovyAreNamedWithCountsAndSourceRoots() throws IOException {
        write("src/commonMain/kotlin/com/acme/A.kt");
        write("src/commonMain/kotlin/com/acme/b/B.kt");
        write("src/jvmMain/kotlin/com/acme/C.kt");
        write("src/main/scala/com/acme/D.scala");
        write("src/main/groovy/E.groovy");
        write("src/main/resources/kept.txt");
        String m = failure(false);
        assertTrue(m.startsWith(WHAT + " has no Java sources in src/main/java, the only directory Ingot compiles"), m);
        assertTrue(m.contains("3 .kt files in src/commonMain/kotlin, src/jvmMain/kotlin"), m);
        assertTrue(m.contains("1 .scala file in src/main/scala"), m);
        assertTrue(m.contains("1 .groovy file in src/main/groovy"), m);
        assertTrue(m.contains(JavaSources.ELIGIBILITY), m);
    }

    @Test
    void javaOutsideSrcMainJavaIsNamed() throws IOException {
        write("src/java9/java/module-info.java");
        write("src/jdk8/java/com/acme/A.java");
        String m = failure(false);
        assertTrue(m.contains("2 .java files in src/java9/java, src/jdk8/java"), m);
    }

    @Test
    void nothingAtAllFails() throws IOException {
        write("README.md");
        write("build.gradle.kts");
        String m = failure(false);
        assertEquals(WHAT + " has no Java sources in src/main/java and no resources in src/main/resources, so its jar would be"
                + " empty. Ingot builds the Java of src/main/java and nothing else (" + JavaSources.ELIGIBILITY + ")", m);
    }

    @Test
    void testsOtherPackagesAndOutputsAreNotSourcesOfThePackage() throws IOException {
        write("src/test/kotlin/LibTest.kt");
        write("src/jvmTest/java/LibTest.java");
        write("src/main/kotlin/member/ingot.toml");
        write("src/main/kotlin/member/src/main/kotlin/M.kt");
        write("src/main/kotlin/.hidden/H.kt");
        write("src/main/kotlin/node_modules/n/N.kt");
        write("src/.hidden/kotlin/H.kt");
        write("build/generated/main/G.java");
        String m = failure(false);
        assertTrue(m.contains("no resources"), "only nothing at all is left: " + m);
    }

    @Test
    void aLocalPackageWithTestsOnlyPassesAndAGitPackageDoesNot() throws IOException {
        write("src/test/java/lib/LibTest.java");
        assertDoesNotThrow(() -> JavaSources.requireLocal(WHAT, dir));
        assertTrue(failure(false).contains("no resources"));
    }

    @Test
    void aLocalPackageWithKotlinFailsEvenWithTests() throws IOException {
        write("src/test/java/lib/LibTest.java");
        write("src/main/kotlin/lib/Lib.kt");
        assertTrue(failure(true).contains("1 .kt file in src/main/kotlin"));
    }

    @Test
    void filesOutsideTheSourceRootsDoNotFailAPackageOfResources() throws IOException {
        // Review of ING-111: only src/<set>/<language> roots count.
        write("src/main/resources/messages.properties");
        write("examples/kotlin/Example.kt");
        write("buildSrc/src/main/kotlin/Conventions.kt");
        write("scripts/release.groovy");
        write("node_modules/pkg/index.java");
        write("docs/snippets/Snippet.java");
        write("src/java/Loose.java");
        assertDoesNotThrow(() -> JavaSources.require(WHAT, dir));
    }

    @Test
    void aLinkedSrcMainJavaIsNamedAsALink() throws IOException {
        write("elsewhere/lib/Lib.java");
        Files.createDirectories(dir.resolve("src/main"));
        try {
            Files.createSymbolicLink(dir.resolve("src/main/java"), dir.resolve("elsewhere"));
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.jupiter.api.Assumptions.abort("this system cannot create symbolic links: " + e.getMessage());
        }
        String m = failure(false);
        assertTrue(m.startsWith(WHAT + ": src/main/java is a link, and Ingot does not follow it"), m);
    }
}
