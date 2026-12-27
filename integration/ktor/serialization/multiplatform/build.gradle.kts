import org.jetbrains.kotlin.gradle.tasks.Kotlin2JsCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("multiplatform")
    id("io.heapy.reflekt")
    kotlin("plugin.serialization")
}

kotlin {
    jvm()
    js { nodejs() }
    sourceSets.commonMain.dependencies {
        implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.11.0")
    }
}

// Exercise a consumer that opts out of serialization on one JVM compilation.
configurations.named("kotlinCompilerPluginClasspathJvmTest") {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-serialization-compiler-plugin-embeddable")
}

tasks.withType<KotlinCompile>().configureEach {
    doFirst {
        val main = name == "compileKotlinJvm"
        check(pluginClasspath.files.any { it.name.startsWith("kotlin-serialization-compiler-plugin-") } == main)
        val orders = compilerOptions.freeCompilerArgs.get().filter { it.startsWith("-Xcompiler-plugin-order=") }
        check(orders == if (main) listOf("-Xcompiler-plugin-order=org.jetbrains.kotlinx.serialization>io.heapy.reflekt")
            else emptyList<String>()) { orders }
    }
}

tasks.withType<Kotlin2JsCompile>().configureEach {
    doFirst {
        check(pluginClasspath.files.none { it.name.startsWith("reflekt-compiler-") })
        check(compilerOptions.freeCompilerArgs.get().none { it.startsWith("-Xcompiler-plugin-order=") })
    }
}
