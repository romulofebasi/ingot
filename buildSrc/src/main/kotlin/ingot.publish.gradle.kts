// Publication conventions for the modules released to Maven Central (ING-46, RELEASING.md):
// sources and javadoc jars, the POM metadata Central requires, OpenPGP signatures and the
// `staging` repository that scripts/publish-stage.sh fills and scripts/publish-central.sh
// uploads as one bundle.
//
// Signing uses an in-memory key from the SIGNING_KEY (ASCII-armored private key) and
// SIGNING_PASSWORD environment variables. Without SIGNING_KEY nothing is signed, so `check`
// and the functional tests never need a key; scripts/check-bundle.sh rejects an unsigned bundle.
plugins {
    `java-library`
    `maven-publish`
    signing
}

java {
    withJavadocJar()
}

// Every published jar carries the license and the notice (Apache License 2.0, section 4).
val legal = rootProject.layout.projectDirectory.files("LICENSE", "NOTICE")
tasks.withType<Jar>().configureEach {
    metaInf { from(legal) }
}

val website ="https://febasi.com.br/products/ingot"
// scripts/move-references.sh rewrites the repository slug when the repository moves.
val repository = "https://github.com/romulofebasi/ingot"
val projectDescription = provider { project.description }
val releaseTag = provider { "v${project.version}" }

publishing {
    publications.withType<MavenPublication>().configureEach {
        pom {
            // Conventions, so a plugin marker keeps the name and description java-gradle-plugin gives it.
            name.convention(project.name)
            description.convention(projectDescription)
            url = website
            inceptionYear = "2026"
            licenses {
                license {
                    name = "Apache-2.0"
                    url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    distribution = "repo"
                }
            }
            organization {
                name = "Febasi"
                url = "https://febasi.com.br"
            }
            developers {
                developer {
                    id = "febasi"
                    name = "Febasi"
                    organization = "Febasi"
                    organizationUrl = "https://febasi.com.br"
                }
            }
            scm {
                url = repository
                connection = "scm:git:$repository.git"
                developerConnection = "scm:git:$repository.git"
                tag = releaseTag
            }
            issueManagement {
                system = "GitHub"
                url = "$repository/issues"
            }
        }
    }
    repositories {
        maven {
            name = "staging"
            url = uri(rootProject.layout.buildDirectory.dir("staging/repository"))
        }
    }
}

val signingKey = providers.environmentVariable("SIGNING_KEY")
val signingPassword = providers.environmentVariable("SIGNING_PASSWORD")

signing {
    isRequired = signingKey.isPresent
    if (signingKey.isPresent) {
        useInMemoryPgpKeys(signingKey.get(), signingPassword.getOrElse(""))
    }
    sign(publishing.publications)
}
