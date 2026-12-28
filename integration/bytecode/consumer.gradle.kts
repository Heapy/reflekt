import io.heapy.reflekt.ReflectionMode
import io.heapy.reflekt.ReflektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    kotlin("jvm") apply false
    id("io.heapy.reflekt") apply false
}

// Resolve optional fallback only for artifact inspection. Keep it off both app classpaths.
val artifacts = configurations.create("runtimeArtifacts") { isTransitive = false }
val release = file("../../gradle.properties").readLines().single { it.startsWith("version=") }.substringAfter("=")
listOf("core", "runtime", "lite", "dsl", "fallback").forEach { module ->
    dependencies.add(artifacts.name, "io.heapy.reflekt:reflekt-$module:$release")
}
tasks.register<Sync>("runtimeJars") {
    from(artifacts)
    into(layout.buildDirectory.dir("runtime"))
}

// Compile JMH separately so the application under verification stays unchanged.
val harness = configurations.create("jmhHarness")
dependencies.add(harness.name, "org.openjdk.jmh:jmh-generator-annprocess:1.37")
tasks.register<Sync>("jmhJars") {
    from(harness)
    into(layout.buildDirectory.dir("jmh"))
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "io.heapy.reflekt")
    val strict = name == "strict"
    extensions.configure<ReflektExtension> {
        dsl.set(true)
        lite.set(true)
        mode.set(if (strict) ReflectionMode.STRICT else ReflectionMode.REPORT)
    }
    extensions.configure<KotlinJvmProjectExtension> {
        val folders = if (strict) listOf("static") else listOf("static", "dynamic")
        sourceSets.getByName("main").kotlin.setSrcDirs(folders.map { rootProject.file(it) })
        compilerOptions.freeCompilerArgs.addAll("-Xverify-ir=error",
            "-Xdump-directory=" + layout.buildDirectory.dir("ir").get().asFile,
            "-Xphases-to-dump-before=JvmUpgradeCallableReferences")
        if (!strict) compilerOptions.freeCompilerArgs.addAll(
            "-P", "plugin:io.heapy.reflekt:traceDecisions=true")
    }
    tasks.register<Sync>("bundle") {
        from(tasks.named("jar"))
        from(configurations.getByName("runtimeClasspath"))
        into(layout.buildDirectory.dir("bundle"))
    }
}
