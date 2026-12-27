plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin {
    compilerOptions.jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY)
    sourceSets.main { kotlin.srcDir("../shared") }
}

dependencies {
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("core") { from(components["java"]) } }
tasks.test { useJUnitPlatform() }
