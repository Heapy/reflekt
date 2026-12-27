pluginManagement {
    repositories {
        maven { url = uri("../build/repo") }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("multiplatform") version providers.gradleProperty("compiler").getOrElse("2.5.0")
        id("io.heapy.reflekt.portable") version "2.0.0-SNAPSHOT"
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri("../build/repo") }
        mavenCentral()
    }
}
rootProject.name = "reflekt-portable"
include("consumer")
// The artifact test must fail if it accidentally falls back to local catalog sources.
if (!providers.gradleProperty("published").isPresent) include("catalog")
