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
    api(project(":reflekt-runtime"))
    api("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
    // Lite requests metadata 2.0.20, which cannot read classes emitted by either supported compiler.
    runtimeOnly("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.21")
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("lite") { from(components["java"]) } }
