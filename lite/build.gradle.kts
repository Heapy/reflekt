import org.gradle.api.artifacts.component.ProjectComponentIdentifier

plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":reflekt-runtime"))
    api("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
    // Lite requests metadata 2.0.20, which cannot read classes emitted by either supported compiler.
    runtimeOnly("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.21")
    testImplementation(kotlin("test"))
    testImplementation(project(":reflekt-dsl"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test { useJUnitPlatform() }
tasks.compileTestKotlin {
    // The hand-written test index consumes the same internal registration constants as generated code.
    friendPaths.from(configurations.testCompileClasspath.get().incoming.artifactView {
        componentFilter { it is ProjectComponentIdentifier && it.projectPath == ":reflekt-core" }
    }.files)
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("lite") { from(components["java"]) } }
