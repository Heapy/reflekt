import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import org.jetbrains.kotlin.gradle.tasks.Kotlin2JsCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

plugins {
    kotlin("multiplatform")
    `maven-publish`
}
apply(from = rootProject.file("../gradle/publication.gradle.kts"))
group = "io.heapy.reflekt"
version = "2.0.0-SNAPSHOT"

kotlin {
    explicitApi()
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation()
}

// Keep absolute checkout paths out of the IR stored in published KLIBs.
val relativeSources = "-Xklib-relative-path-base=" + layout.projectDirectory.asFile.absolutePath
tasks.withType<KotlinNativeCompile>().configureEach { compilerOptions.freeCompilerArgs.add(relativeSources) }
tasks.withType<Kotlin2JsCompile>().configureEach { compilerOptions.freeCompilerArgs.add(relativeSources) }

// Gradle 8 preserves timestamps in the Apple metadata archives by default.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

publishing {
    repositories {
        maven { name = "fixture"; url = uri("../../build/repo") }
        maven { name = "staging"; url = uri("../../build/staging") }
        maven { name = "mixed"; url = uri("../build/mixed") }
    }
    publications.withType<MavenPublication>().configureEach {
        artifactId = "reflekt-portable" + artifactId.removePrefix(project.name)
    }
}
