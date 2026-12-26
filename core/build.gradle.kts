plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin {
    sourceSets.main { kotlin.srcDir("../shared") }
}

dependencies {
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("core") { from(components["java"]) } }
tasks.test { useJUnitPlatform() }
