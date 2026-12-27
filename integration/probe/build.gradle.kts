plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
kotlin.sourceSets.main { kotlin.srcDir("../scenarios") }
application { mainClass = "cases.ScenariosKt" }
if (providers.gradleProperty("badFormat").isPresent) {
    kotlin.sourceSets.main { kotlin.include("Contracts.kt") }
    configurations.compileClasspath { exclude(group = "io.heapy.reflekt") }
    dependencies {
        implementation(project(":incompatible-runtime"))
        implementation(kotlin("reflect"))
    }
}

reflekt {
    mode.set(providers.gradleProperty("policy").map { io.heapy.reflekt.ReflectionMode.valueOf(it) }
        .orElse(io.heapy.reflekt.ReflectionMode.HYBRID))
}

if (providers.gradleProperty("traceDecisions").isPresent) {
    kotlin.compilerOptions.freeCompilerArgs.addAll("-P", "plugin:io.heapy.reflekt:traceDecisions=true")
}
