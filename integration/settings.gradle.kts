pluginManagement {
    repositories {
        maven { url = uri("../../build/repo") }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("jvm") version providers.gradleProperty("compiler").get()
        id("org.jetbrains.reflekt") version "2.0.0-SNAPSHOT"
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri("../../build/repo") }
        mavenCentral()
    }
}
rootProject.name = "reflekt-consumer"
include("app", "lib")
