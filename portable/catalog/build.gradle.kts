import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    kotlin("multiplatform")
    `maven-publish`
}
group = "io.heapy.reflekt"
version = "2.0.0-SNAPSHOT"

kotlin {
    explicitApi()
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation()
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
