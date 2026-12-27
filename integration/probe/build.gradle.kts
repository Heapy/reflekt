plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
kotlin.sourceSets.main { kotlin.srcDir("../scenarios") }
application { mainClass = "cases.ScenariosKt" }
// Exercise the same transformed bytecode when another dependency supplies kotlin-reflect at runtime.
tasks.register<JavaExec>("runWithFull") {
    classpath(sourceSets.main.get().runtimeClasspath, configurations.compileClasspath)
    mainClass.set(application.mainClass)
    doFirst { check(classpath.files.any { it.name.startsWith("kotlin-reflect-") }) }
}
if (providers.gradleProperty("badFormat").isPresent) {
    kotlin.sourceSets.main { kotlin.include("Contracts.kt") }
    configurations.compileClasspath { exclude(group = "io.heapy.reflekt") }
    dependencies {
        implementation(project(":incompatible-runtime"))
        implementation(kotlin("reflect"))
    }
}

if (providers.gradleProperty("missingAdapter").isPresent) {
    kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../incompatible-runtime/adapter")) }
    configurations.compileClasspath { exclude(group = "io.heapy.reflekt", module = "reflekt-runtime") }
    dependencies { implementation("io.heapy.reflekt:reflekt-core:2.0.0-SNAPSHOT") }
}

reflekt {
    mode.set(providers.gradleProperty("policy").map { io.heapy.reflekt.ReflectionMode.valueOf(it) }
        .orElse(io.heapy.reflekt.ReflectionMode.HYBRID))
}

if (providers.gradleProperty("traceDecisions").isPresent) {
    kotlin.compilerOptions.freeCompilerArgs.addAll("-P", "plugin:io.heapy.reflekt:traceDecisions=true")
}
