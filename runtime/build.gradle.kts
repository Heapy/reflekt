plugins {
    kotlin("jvm")
    `java-library`
    id("org.jetbrains.dokka") version "2.3.1"
    `maven-publish`
}
dependencies {
    api(project(":reflekt-core"))
    testImplementation(kotlin("reflect"))
    testRuntimeOnly(project(":reflekt-fallback"))
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
publishing { publications.create<MavenPublication>("runtime") { from(components["java"]) } }

kotlin {
    jvmToolchain(17)
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
}

java { withSourcesJar() }
