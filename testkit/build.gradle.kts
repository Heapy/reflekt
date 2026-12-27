import java.util.Properties

plugins {
    kotlin("jvm") version "2.5.0"
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation(gradleTestKit())
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // The local Maven repository is rebuilt in place. Always exercise its current publications.
    doNotTrackState("Exercises external Gradle builds against a mutable fixture repository")
    systemProperty("compiler", providers.gradleProperty("compiler").getOrElse("2.5.0"))
    systemProperty("reflektVersion", Properties().apply {
        file("../gradle.properties").inputStream().use { load(it) }
    }.getProperty("version"))
    systemProperty("gradleInstallation", requireNotNull(gradle.gradleHomeDir))
    systemProperty("fixtureRepository", file("../build/repo"))
    systemProperty("fixtures", file("fixtures"))
    systemProperty("producerSources", file(".."))
    systemProperty("workspace", layout.buildDirectory.dir("consumers").get().asFile)
    testLogging { events("passed", "failed") }
}
