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
    implementation(project(":reflekt-core"))
    compileOnly(kotlin("reflect"))
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("fallback") { from(components["java"]) } }
