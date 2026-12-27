pluginManagement {
    repositories {
        maven { url = uri("../repo") }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        val version = providers.gradleProperty("compiler").get()
        kotlin("jvm") version version
        kotlin("multiplatform") version version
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

rootProject.name = "serialization-interop"
include("full", "lite", "first", "firstLite", "last", "lastLite", "multiplatform")
