plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}
dependencies {
    api(kotlin("reflect"))
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
publishing { publications.create<MavenPublication>("runtime") { from(components["java"]) } }

kotlin {
    jvmToolchain(17)
    sourceSets.main { kotlin.srcDir("../shared") }
}
