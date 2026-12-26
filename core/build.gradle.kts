plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin {
    jvmToolchain(17)
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
    sourceSets.main { kotlin.srcDir("../shared") }
}

dependencies {
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("core") { from(components["java"]) } }
tasks.test { useJUnitPlatform() }
