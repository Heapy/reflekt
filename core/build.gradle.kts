plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin {
    // Avoid a separate string concatenation bootstrap at each diagnostic site.
    compilerOptions.freeCompilerArgs.add("-Xstring-concat=inline")
    compilerOptions.jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY)
    sourceSets.main { kotlin.srcDir("../shared") }
    // Cross-check the emitter's storage plan against the actual registration methods.
    sourceSets.test { kotlin.srcDir("../compiler/src/commonMain/kotlin/io/heapy/reflekt/model") }
}

dependencies {
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("core") { from(components["java"]) } }
tasks.test { useJUnitPlatform() }
