pluginManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("fixtureRepository").get()) }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("jvm") version providers.gradleProperty("compiler").get()
        id("io.heapy.reflekt") version "2.0.0-SNAPSHOT"
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri(providers.gradleProperty("fixtureRepository").get()) }
        mavenCentral()
    }
}
rootProject.name = "mutation-consumer"
