import io.heapy.reflekt.Optimization
import io.heapy.reflekt.ReflektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    kotlin("jvm") apply false
    id("io.heapy.reflekt") apply false
}

check(Optimization.entries.map { it.name } == providers.gradleProperty("fuzzPasses").get().split(',')) {
    "Fuzz matrix does not cover the published optimizer"
}

// One physical source set, separate compiler invocations. The runner also separates
// the two reference APIs at runtime so Full cannot accidentally service a Lite call.
subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    extensions.configure<KotlinJvmProjectExtension> {
        sourceSets.getByName("main").kotlin.setSrcDirs(listOf(rootProject.file("fixture")))
        compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
    }
    if (name == "oracle") {
        dependencies {
            add("implementation", kotlin("reflect"))
            add("implementation", kotlin("metadata-jvm"))
            add("implementation", "org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
        }
    } else {
        apply(plugin = "io.heapy.reflekt")
        val skip = when (name) {
            "enabled" -> emptySet()
            "disabled" -> Optimization.entries.toSet()
            else -> setOf(Optimization.valueOf(name.removePrefix("without_")))
        }
        extensions.configure<ReflektExtension> {
            lite.set(true)
            disabledOptimizations.set(skip)
        }
    }
    tasks.register<Sync>("bundle") {
        from(tasks.named("jar"))
        from(configurations.getByName("runtimeClasspath"))
        into(layout.buildDirectory.dir("bundle"))
    }
}
