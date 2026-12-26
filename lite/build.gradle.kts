plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin {
    jvmToolchain(17)
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
}

dependencies {
    api(project(":runtime"))
    api("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
    // Lite requests metadata 2.0.20, which cannot read classes emitted by either supported compiler.
    runtimeOnly(kotlin("metadata-jvm"))
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("lite") { from(components["java"]) } }
