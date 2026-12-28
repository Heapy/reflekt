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
        exclusiveContent {
            forRepository { maven { url = uri("../../portable/build/mixed") } }
            filter { includeModule("io.heapy.reflekt", "reflekt-portable-jvm") }
        }
        maven { url = uri("../../build/repo") }
        mavenCentral()
    }
}
rootProject.name = "reflekt-mixed"
include("plain", "multi", "provider")
if (providers.gradleProperty("catalogMode").isPresent) include("markers", "marked", "observer")
