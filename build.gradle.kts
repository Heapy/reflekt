import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    base
    id("org.jetbrains.dokka") version "2.3.1"
    kotlin("jvm") version "2.5.0" apply false
    kotlin("multiplatform") version "2.5.0" apply false
}

apply(from = "gradle/quality.gradle.kts")
apply(from = "gradle/architecture.gradle.kts")
if (providers.gradleProperty("reflekt.pit").isPresent) apply(from = "gradle/mutation.gradle.kts")

val publicLibraries = setOf("reflekt-core", "reflekt-runtime", "reflekt-fallback", "reflekt-lite", "reflekt-dsl")

dependencies {
    for (module in publicLibraries) dokka(project(":$module"))
}

subprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        extensions.configure<KotlinJvmProjectExtension> {
            jvmToolchain(17)
            explicitApi()
            @OptIn(ExperimentalAbiValidation::class)
            abiValidation()
        }
    }
    if (name in publicLibraries) {
        apply(plugin = "org.jetbrains.dokka")
        pluginManager.withPlugin("java-library") {
            // Libraries implement the latest KCallable ABI without forcing its stdlib onto older consumers.
            dependencies.add("api", "org.jetbrains.kotlin:kotlin-stdlib:2.4.21")
            dependencies { add("compileOnly", kotlin("stdlib")) }
        }
    }
    apply(plugin = "maven-publish")
    // Removing the final service can leave empty directories in both resources and their source tree.
    tasks.withType<org.gradle.jvm.tasks.Jar>().configureEach { includeEmptyDirs = false }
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
        if (project.name in publicLibraries) {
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
            if (providers.gradleProperty("stageRelease").isPresent && project.name != "reflekt-gradle-plugin") artifact(apiJar)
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
    dependsOn(":dokkaGeneratePublicationHtml", ":reflekt-compiler:operationTable")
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
        from(layout.buildDirectory.dir("dokka/html")) { into("api") }
    }
}
