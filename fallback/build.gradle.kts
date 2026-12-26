plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

dependencies {
    implementation(project(":reflekt-core"))
    compileOnly(kotlin("reflect"))
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("fallback") { from(components["java"]) } }
