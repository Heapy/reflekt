pluginManagement {
    repositories {
        maven { url = uri("../../build/repo") }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        val version = providers.gradleProperty("compiler").getOrElse("2.5.0")
        kotlin("multiplatform") version version
        kotlin("jvm") version version
        id("io.heapy.reflekt") version "2.0.0-SNAPSHOT"
        id("io.heapy.reflekt.portable") version "2.0.0-SNAPSHOT"
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri("../../build/repo") }
        mavenCentral()
    }
}
rootProject.name = "reflekt-mixed"
include("plain", "multi", "provider")
