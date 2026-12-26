plugins {
    base
    kotlin("jvm") version "2.5.0" apply false
    kotlin("multiplatform") version "2.5.0" apply false
}

subprojects {
    apply(plugin = "maven-publish")
    extensions.configure<PublishingExtension> {
        repositories.maven {
            name = "fixture"
            url = rootProject.layout.buildDirectory.dir("repo").get().asFile.toURI()
        }
    }
}

subprojects {
    val apiJar = tasks.register<Jar>("apiJar") {
        archiveClassifier.set("javadoc")
        destinationDirectory.set(layout.buildDirectory.dir("docs"))
        archiveBaseName.set(project.name)
        if (project.name == "runtime") {
            dependsOn("dokkaGeneratePublicationHtml")
            from(layout.buildDirectory.dir("dokka/html"))
        } else {
            from(rootProject.file("docs"))
        }
    }
    extensions.configure<PublishingExtension> {
        repositories.maven {
            name = "staging"
            url = rootProject.layout.buildDirectory.dir("staging").get().asFile.toURI()
        }
        publications.withType<MavenPublication>().configureEach {
            pom {
                name.set("Reflekt ${project.name}")
                description.set("Compile-time Kotlin discovery and reflection using K2")
                url.set("https://heapy.github.io/reflekt/")
                licenses {
                    license {
                        name.set("Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0")
                    }
                }
                developers { developer { id.set("Heapy"); name.set("Heapy") } }
                scm {
                    connection.set("scm:git:https://github.com/Heapy/reflekt.git")
                    developerConnection.set("scm:git:ssh://git@github.com/Heapy/reflekt.git")
                    url.set("https://github.com/Heapy/reflekt")
                }
            }
            if (providers.gradleProperty("stageRelease").isPresent && project.name != "gradle-plugin") artifact(apiJar)
        }
    }
    if (providers.gradleProperty("stageRelease").isPresent) {
        apply(plugin = "signing")
        val publications = extensions.getByType<PublishingExtension>().publications
        extensions.configure<SigningExtension> {
            useInMemoryPgpKeys(providers.environmentVariable("SIGNING_KEY").orNull,
                providers.environmentVariable("SIGNING_PASSWORD").orNull)
            sign(publications)
        }
    }
}

val docsVersion = version.toString()
tasks.register<Sync>("site") {
    dependsOn(":runtime:dokkaGeneratePublicationHtml", ":compiler:operationTable")
    into(layout.buildDirectory.dir("site"))
    inputs.property("docsVersion", docsVersion)
    fun CopySpec.guide(api: String, versionLink: String) {
        from("docs/measurements.js") {
            rename { "measurements.json" }
            filter { line -> line.removePrefix("const measurements = ") }
        }
        from("compiler/build/capabilities")
        from("docs") {
            exclude("operations.html")
            filesMatching("index.html") {
                filter { line -> line.replace("<!-- published-api -->",
                    """<p><a href="$versionLink">$docsVersion guide</a> · <a href="$api">API reference</a></p>""") }
            }
        }
    }
    guide("$docsVersion/api/", "$docsVersion/")
    into(docsVersion) {
        guide("api/", "./")
        from("runtime/build/dokka/html") { into("api") }
    }
}
