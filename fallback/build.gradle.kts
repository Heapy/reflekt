plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":reflekt-core"))
    compileOnly(kotlin("reflect"))
    testImplementation(kotlin("reflect"))
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform() }

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("fallback") { from(components["java"]) } }
