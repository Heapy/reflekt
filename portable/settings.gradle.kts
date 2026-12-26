pluginManagement {
    repositories {
        maven { url = uri("../build/repo") }
        gradlePluginPortal()
        mavenCentral()
    }
    plugins {
        kotlin("multiplatform") version "2.5.0"
        id("org.jetbrains.reflekt.portable") version "2.0.0-SNAPSHOT"
    }
}
dependencyResolutionManagement {
    repositories {
        maven { url = uri("../build/repo") }
        mavenCentral()
    }
}
rootProject.name = "reflekt-portable"
include("catalog", "consumer")
