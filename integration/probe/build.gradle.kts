plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
kotlin.sourceSets.main { kotlin.srcDir("../scenarios") }
application { mainClass = "cases.ScenariosKt" }

fun JavaExec.reportRuntime(expectFull: Boolean) {
    val disabled = project.extensions.getByType<io.heapy.reflekt.ReflektExtension>().disabledOptimizations
    doFirst {
        val full = classpath.files.any { it.name.startsWith("kotlin-reflect-") }
        check(full == expectFull)
        val passes = disabled.get().map { it.name }.sorted().joinToString(",").ifEmpty { "none" }
        println("Probe runtime full=$full disabled=$passes")
    }
}
tasks.named<JavaExec>("run") { reportRuntime(false) }
// Exercise the same transformed bytecode when another dependency supplies kotlin-reflect at runtime.
tasks.register<JavaExec>("runWithFull") {
    classpath(sourceSets.main.get().runtimeClasspath, configurations.compileClasspath)
    mainClass.set(application.mainClass)
    reportRuntime(true)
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

if (providers.gradleProperty("ambiguousParent").isPresent) {
    kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../incompatible-runtime/parents")) }
    reflekt { indexIncludes.set(setOf("elsewhere.*")) }
}

providers.gradleProperty("incompatibleIndex").orNull?.let { fixture ->
    require(fixture == "index" || fixture == "metadata")
    kotlin.sourceSets.main { kotlin.setSrcDirs(listOf("../incompatible-runtime/$fixture")) }
    reflekt { indexIncludes.set(setOf("io.heapy.reflekt.$fixture.Probe")) }
}

reflekt {
    mode.set(providers.gradleProperty("policy").map { io.heapy.reflekt.ReflectionMode.valueOf(it) }
        .orElse(io.heapy.reflekt.ReflectionMode.HYBRID))
}

if (providers.gradleProperty("traceDecisions").isPresent) {
    kotlin.compilerOptions.freeCompilerArgs.addAll("-P", "plugin:io.heapy.reflekt:traceDecisions=true")
}
