plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}
dependencies {
    api(project(":reflekt-core"))
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }
publishing { publications.create<MavenPublication>("runtime") { from(components["java"]) } }

java { withSourcesJar() }
