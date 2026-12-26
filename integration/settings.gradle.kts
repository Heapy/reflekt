pluginManagement {
    repositories {
        maven { url = uri(if (rootDir.parentFile.name == "build") "../repo" else "../build/repo") }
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
        maven { url = uri(if (rootDir.parentFile.name == "build") "../repo" else "../build/repo") }
        mavenCentral()
    }
}
rootProject.name = "reflekt-consumer"
include("app", "lib", "regression", "foreign", "optional")
include("oracle", "probe", "minimal")
if (providers.gradleProperty("badFormat").isPresent) include("incompatible-runtime")
include("benchmarks")
include("lite")
include("regression-lib", "regression-consumer")
if (providers.gradleProperty("engine").isPresent) include("api-benchmarks")
if (providers.gradleProperty("scaleEngine").isPresent) include("scale")
