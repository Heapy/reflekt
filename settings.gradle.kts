plugins {
    kotlin("compiler.plugin.devkit") version "0.2.3"
}
dependencyResolutionManagement { repositories { mavenCentral() } }
rootProject.name = "reflekt"
include(":runtime", ":compiler", ":gradle-plugin", ":reflekt-core")
project(":reflekt-core").projectDir = file("core")
include(":reflekt-fallback")
project(":reflekt-fallback").projectDir = file("fallback")
include(":reflekt-lite")
project(":reflekt-lite").projectDir = file("lite")
include(":reflekt-dsl")
project(":reflekt-dsl").projectDir = file("dsl")
