import io.heapy.reflekt.Optimization
import io.heapy.reflekt.ReflektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    kotlin("jvm") apply false
    kotlin("multiplatform") apply false
    kotlin("plugin.serialization") apply false
    id("io.heapy.reflekt") apply false
}

val compiler = providers.gradleProperty("compiler").get()
val conflict = providers.gradleProperty("conflict").isPresent
val matrix = listOf("full", "lite", "first", "firstLite", "last", "lastLite")

configure(matrix.map { project(":$it") }) {
    val liteMode = name.endsWith("lite", ignoreCase = true)
    val first = name.startsWith("first")
    val last = name.startsWith("last")
    apply(plugin = "org.jetbrains.kotlin.jvm")
    if (first) apply(plugin = "io.heapy.reflekt")
    apply(plugin = "org.jetbrains.kotlin.plugin.serialization")
    if (last) apply(plugin = "io.heapy.reflekt")
    dependencies.add("implementation", "org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    if (first || last) {
        extensions.configure<ReflektExtension> {
            lite.set(liteMode)
            if (last) disabledOptimizations.set(Optimization.entries.toSet())
        }
    } else if (liteMode) {
        dependencies.add("implementation", "org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
        dependencies.add("implementation", "org.jetbrains.kotlin:kotlin-metadata-jvm:$compiler")
    } else {
        dependencies.add("implementation", "org.jetbrains.kotlin:kotlin-reflect:$compiler")
    }
    extensions.configure<KotlinJvmProjectExtension> {
        sourceSets.getByName("main").kotlin.setSrcDirs(
            listOf("shared", if (liteMode) "lite" else "full").map { rootProject.file("src/$it") },
        )
        compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
        if (last || conflict && first) {
            val order = if (last) "org.jetbrains.kotlinx.serialization>io.heapy.reflekt"
                else "io.heapy.reflekt>org.jetbrains.kotlinx.serialization"
            compilerOptions.freeCompilerArgs.add("-Xcompiler-plugin-order=$order")
        }
    }
    tasks.register<JavaExec>("probe") {
        classpath(tasks.named("jar"), configurations.getByName("runtimeClasspath"))
        mainClass.set("probe.MainKt")
        jvmArgs("-Xverify:all")
        doFirst {
            val names = classpath.files.map { it.name }
            check(names.none { it.startsWith("reflekt-fallback-") })
            check(names.any { it.startsWith("kotlin-reflect-") } == (!liteMode && !first && !last))
            check(names.any { it.startsWith("reflekt-runtime-") } == (first || last))
        }
    }
}

tasks.register("probe") {
    dependsOn(matrix.map { ":$it:probe" })
    dependsOn(":multiplatform:compileKotlinJvm", ":multiplatform:compileTestKotlinJvm",
        ":multiplatform:compileKotlinJs")
}
