pluginManagement {
    repositories {
        maven { url = uri("../repo") }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        val version = providers.gradleProperty("compiler").get()
        kotlin("jvm") version version
        kotlin("plugin.serialization") version version
        id("io.heapy.reflekt") version providers.gradleProperty("reflektVersion").get()
    }
}

dependencyResolutionManagement {
    repositories {
        maven { url = uri("../repo") }
        mavenCentral()
    }
}

rootProject.name = "ktor-application"
include("bridge", "legacy", "server", "full", "lite", "generated", "generatedLite")
