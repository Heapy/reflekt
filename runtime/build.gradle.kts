plugins {
    kotlin("jvm")
    `java-library`
    id("org.jetbrains.dokka") version "2.3.1"
    `maven-publish`
}
dependencies {
    api(kotlin("reflect"))
    compileOnly("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
publishing { publications.create<MavenPublication>("runtime") { from(components["java"]) } }

kotlin {
    jvmToolchain(17)
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
    sourceSets.main { kotlin.srcDir("../shared") }
}

java { withSourcesJar() }
