pluginManagement {
    repositories {
        maven { url = uri("../../build/repo") }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("jvm") version providers.gradleProperty("compiler").getOrElse("2.5.0")
        id("io.heapy.reflekt") version "2.0.0-SNAPSHOT"
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri("../../build/repo") }
        mavenCentral()
    }
}
rootProject.name = "reflekt-retention"
include("payload")
