package br.com.febasi.ingot.bench.compare;

import br.com.febasi.ingot.bench.compare.Fixture.Library;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The consumer project of each {@link Variant}: the same {@code Main} class calling
 * {@code lib-a}, configured as each tool recommends. {@code extra} is the version of
 * {@code lib-c} that {@code add-one} adds, or {@code null}.
 */
final class Projects {
    static final String MAIN = """
            package com.example.app;

            public final class Main {
                private Main() {}

                public static void main(String[] args) {
                    System.out.println(com.example.bench.liba.Greeter.greet());
                }
            }
            """;

    /** What {@code gradle init} writes in Gradle 9: configuration cache, build cache, parallel. */
    static final String GRADLE_PROPERTIES = """
            org.gradle.configuration-cache=true
            org.gradle.caching=true
            org.gradle.parallel=true
            """;

    private Projects() {}

    /** Settings shared by every Gradle consumer. */
    record Urls(String maven, String pluginRepository, String ingotVersion) {}

    static Map<String, String> files(Variant v, Urls urls, String extra) {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("src/main/java/com/example/app/Main.java", MAIN);
        switch (v) {
            case MAVEN_39, MAVEN_4 -> f.put("pom.xml", pom(registryDependencies(extra), urls.maven()));
            case INGOT_MAVEN_39, INGOT_MAVEN_4 -> {
                f.put("pom.xml", pom(ingotMavenDependencies(extra), null));
                f.put(".mvn/extensions.xml", extensions(urls.ingotVersion()));
                f.put("ingot.toml", manifest(extra));
            }
            case GRADLE -> {
                f.put("settings.gradle.kts", """
                        dependencyResolutionManagement {
                            repositories {
                                maven {
                                    name = "bench"
                                    url = uri("%s")
                                    credentials(PasswordCredentials::class)
                                }
                            }
                        }

                        rootProject.name = "app"
                        """.formatted(urls.maven()));
                f.put("build.gradle.kts", gradleBuild(registryGradleDependencies(extra)));
                f.put("gradle.properties", GRADLE_PROPERTIES);
            }
            case GRADLE_COMPOSITE -> {
                StringBuilder settings = new StringBuilder("rootProject.name = \"app\"\n\nincludeBuild(\"../lib-a\")\nincludeBuild(\"../lib-b\")\n");
                if (extra != null) {
                    settings.append("includeBuild(\"../lib-c\")\n");
                }
                f.put("settings.gradle.kts", settings.toString());
                f.put("build.gradle.kts", gradleBuild(registryGradleDependencies(extra == null ? null : Fixture.VERSION)));
                f.put("gradle.properties", GRADLE_PROPERTIES);
            }
            case INGOT_GRADLE -> {
                f.put("settings.gradle.kts", """
                        pluginManagement {
                            repositories {
                                maven { url = uri("%s") }
                            }
                        }

                        plugins {
                            id("br.com.febasi.ingot") version "%s"
                        }

                        rootProject.name = "app"
                        """.formatted(urls.pluginRepository(), urls.ingotVersion()));
                StringBuilder deps = new StringBuilder("    implementation(ingot(\"" + Fixture.LIB_A.path() + "\"))\n");
                if (extra != null) {
                    deps.append("    implementation(ingot(\"").append(Fixture.LIB_C.path()).append("\"))\n");
                }
                f.put("build.gradle.kts", gradleBuild(deps.toString()));
                f.put("gradle.properties", GRADLE_PROPERTIES);
                f.put("ingot.toml", manifest(extra));
            }
            case INGOT_CLI -> {
                f.remove("src/main/java/com/example/app/Main.java");
                f.put("ingot.toml", manifest(extra));
            }
            case INGOT_BUILD -> f.put("ingot.toml", manifest(extra));
        }
        return f;
    }

    static String manifest(String extra) {
        StringBuilder sb = new StringBuilder("[package]\nname = \"app\"\njava = \"25\"\n\n[dependencies]\n");
        sb.append('"').append(Fixture.LIB_A.path()).append("\" = \"").append(Fixture.VERSION).append("\"\n");
        if (extra != null) {
            sb.append('"').append(Fixture.LIB_C.path()).append("\" = \"").append(Fixture.VERSION).append("\"\n");
        }
        return sb.toString();
    }

    private static String dependency(String group, String artifact, String version) {
        return "    <dependency>\n      <groupId>" + group + "</groupId>\n      <artifactId>" + artifact + "</artifactId>\n      <version>"
                + version + "</version>\n    </dependency>\n";
    }

    private static String registryDependencies(String extra) {
        String deps = dependency(Fixture.GROUP, Fixture.LIB_A.name(), Fixture.VERSION);
        return extra == null ? deps : deps + dependency(Fixture.GROUP, Fixture.LIB_C.name(), extra);
    }

    private static String ingotMavenDependencies(String extra) {
        String deps = coordinateDependency(Fixture.LIB_A);
        return extra == null ? deps : deps + coordinateDependency(Fixture.LIB_C);
    }

    private static String coordinateDependency(Library lib) {
        String[] c = lib.ingotCoordinate().split(":");
        return dependency(c[0], c[1], Fixture.VERSION);
    }

    static String pom(String dependencies, String repository) {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example.app</groupId>
                  <artifactId>app</artifactId>
                  <version>1.0.0</version>
                  <properties>
                    <maven.compiler.release>25</maven.compiler.release>
                    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                  </properties>
                """);
        if (repository != null) {
            sb.append("  <repositories>\n    <repository>\n      <id>bench</id>\n      <url>").append(repository)
                    .append("</url>\n    </repository>\n  </repositories>\n");
        }
        return sb.append("  <dependencies>\n").append(dependencies).append("  </dependencies>\n</project>\n").toString();
    }

    static String extensions(String version) {
        return """
                <extensions>
                  <extension>
                    <groupId>br.com.febasi.ingot</groupId>
                    <artifactId>ingot-maven-extension</artifactId>
                    <version>%s</version>
                  </extension>
                </extensions>
                """.formatted(version);
    }

    private static String registryGradleDependencies(String extra) {
        String deps = "    implementation(\"" + Fixture.GROUP + ":" + Fixture.LIB_A.name() + ":" + Fixture.VERSION + "\")\n";
        return extra == null ? deps : deps + "    implementation(\"" + Fixture.GROUP + ":" + Fixture.LIB_C.name() + ":" + extra + "\")\n";
    }

    private static String gradleBuild(String dependencies) {
        return "plugins {\n    java\n}\n\ntasks.withType<JavaCompile>().configureEach {\n    options.release = 25\n}\n\ndependencies {\n"
                + dependencies + "}\n";
    }

    /** User settings with the token for the private repository, as GitHub Packages documents it. */
    static String mavenUserSettings(String token) {
        return """
                <settings>
                  <servers>
                    <server>
                      <id>bench</id>
                      <username>bench</username>
                      <password>%s</password>
                    </server>
                  </servers>
                </settings>
                """.formatted(token);
    }

    /**
     * Global settings of the harness, not of the user: Maven Central is mirrored by an empty
     * local directory, so the lookups Maven makes there for the private artifacts miss
     * without leaving the machine, and the tool's own plugins come from the seeded local
     * repository.
     */
    static String mavenGlobalSettings(String emptyCentralUrl) {
        return """
                <settings>
                  <mirrors>
                    <mirror>
                      <id>central</id>
                      <mirrorOf>central</mirrorOf>
                      <url>%s</url>
                    </mirror>
                  </mirrors>
                </settings>
                """.formatted(emptyCentralUrl);
    }

    /** A project without dependencies, built once per Maven version to seed its plugins. */
    static Map<String, String> seedProject() {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("pom.xml", pom("", null));
        f.put("src/main/java/com/example/app/Main.java", "package com.example.app;\n\npublic final class Main {\n    private Main() {}\n}\n");
        return f;
    }
}
