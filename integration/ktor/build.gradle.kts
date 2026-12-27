import io.heapy.reflekt.ReflectionMode
import io.heapy.reflekt.ReflektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    kotlin("jvm") apply false
    kotlin("plugin.serialization") apply false
    id("io.heapy.reflekt") apply false
}

val ktor = "3.5.1"
val compiler = providers.gradleProperty("compiler").get()
val handlers = listOf("full", "lite", "generated", "generatedLite")

project(":bridge") { apply(plugin = "java-library") }

subprojects {
    if (name == "bridge") return@subprojects
    apply(plugin = "org.jetbrains.kotlin.jvm")
    if (name == "legacy") {
        dependencies.add("implementation", "org.jetbrains.kotlin:kotlin-reflect:$compiler")
        return@subprojects
    }
    dependencies { add("compileOnly", project(":bridge")) }
    apply(plugin = "org.jetbrains.kotlin.plugin.serialization")
    if (name == "server") {
        dependencies {
            // Frozen in an earlier build. The host needs Full and the handlers do not share its loader.
            add("implementation", files(rootProject.file("legacy/build/libs/legacy.jar")))
            add("implementation", "org.jetbrains.kotlin:kotlin-reflect:$compiler")
            for (artifact in listOf("server-core", "server-test-host", "server-content-negotiation",
                                     "serialization-kotlinx-json")) {
                add("implementation", "io.ktor:ktor-$artifact:$ktor")
            }
        }
    } else {
        dependencies.add("implementation", "org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
        val useLite = name.endsWith("lite", ignoreCase = true)
        val generated = name.startsWith("generated")
        if (generated) {
            apply(plugin = "io.heapy.reflekt")
            extensions.configure<ReflektExtension> {
                lite.set(useLite)
                mode.set(ReflectionMode.REPORT)
            }
        } else if (useLite) {
            dependencies.add("implementation", "org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
            dependencies.add("implementation", "org.jetbrains.kotlin:kotlin-metadata-jvm:$compiler")
        } else {
            dependencies.add("implementation", "org.jetbrains.kotlin:kotlin-reflect:$compiler")
        }
        extensions.configure<KotlinJvmProjectExtension> {
            sourceSets.getByName("main").kotlin.setSrcDirs(
                listOf("shared", if (useLite) "lite" else "full").map { rootProject.file("handlers/$it") })
            compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
        }
    }
    tasks.register<Sync>("bundle") {
        from(tasks.named("jar"))
        from(configurations.getByName("runtimeClasspath"))
        into(rootProject.layout.buildDirectory.dir("apps/${project.name}"))
    }
}
tasks.register("bundle") {
    dependsOn(":bridge:jar", ":server:bundle")
    dependsOn(handlers.map { ":$it:bundle" })
}
