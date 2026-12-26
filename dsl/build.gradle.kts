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
    testImplementation(kotlin("reflect"))
    testRuntimeOnly(project(":reflekt-fallback"))
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("dsl") { from(components["java"]) } }
tasks.test { useJUnitPlatform() }
