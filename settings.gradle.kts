plugins {
    kotlin("compiler.plugin.devkit") version "0.2.3"
}
dependencyResolutionManagement { repositories { mavenCentral() } }
rootProject.name = "reflekt"

for (module in listOf("core", "runtime", "lite", "fallback", "dsl", "compiler", "gradle-plugin")) {
    include(":reflekt-$module")
    project(":reflekt-$module").projectDir = file(module)
}
