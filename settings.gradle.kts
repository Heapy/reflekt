plugins {
    kotlin("compiler.plugin.devkit") version "0.2.3"
}
dependencyResolutionManagement { repositories { mavenCentral() } }
rootProject.name = "reflekt"
include(":runtime", ":compiler", ":gradle-plugin")
