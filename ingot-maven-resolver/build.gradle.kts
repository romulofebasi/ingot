// ingot-maven-resolver: Maven artifacts for standalone mode (ING-34, ADR-0018). It is the only
// module that depends on Maven Resolver; ingot-core never depends on it (ADR-0009 rule 3,
// ADR-0013), and the CLI does not bundle it until the standalone build (ING-16) needs it.
plugins {
    id("ingot.java")
    `java-test-fixtures`
}

description = "Resolves maven: coordinates for standalone mode with Maven Resolver, pinned in ingot.lock."

// Maven Resolver 2.x with its Maven 3 model builder, created by RepositorySystemSupplier
// without Sisu or Guice. The JDK HTTP transport replaces the Apache one, so no HTTP client
// library is added.
val resolverVersion = "2.0.26"

dependencies {
    api(project(":ingot-core"))
    implementation("org.apache.maven.resolver:maven-resolver-supplier-mvn3:$resolverVersion") {
        exclude(group = "org.apache.maven.resolver", module = "maven-resolver-transport-apache")
        exclude(group = "org.slf4j", module = "jcl-over-slf4j")
    }
    implementation("org.apache.maven.resolver:maven-resolver-transport-jdk:$resolverVersion")
    testImplementation(testFixtures(project(":ingot-core")))
    testRuntimeOnly("org.slf4j:slf4j-nop:2.0.17")
}

tasks.withType<JavaCompile>().configureEach {
    // Maven Resolver's classes carry javax.inject annotations for Sisu, which this module does
    // not use and does not ship; javac only notes that the annotation type is missing.
    options.compilerArgs.add("-Xlint:-classfile")
}
