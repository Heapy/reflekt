plugins {
    kotlin("jvm") apply false
    id("io.heapy.reflekt") apply false
}

subprojects {
    plugins.withId("io.heapy.reflekt") {
        extensions.configure<io.heapy.reflekt.ReflektExtension> {
            disabledOptimizations.set(providers.gradleProperty("disabledOptimizations").map { setting ->
                if (setting == "all") io.heapy.reflekt.Optimization.values().toSet()
                else setting.split(",").map { io.heapy.reflekt.Optimization.valueOf(it) }.toSet()
            }.orElse(emptySet()))
        }
    }
    plugins.withId("org.jetbrains.kotlin.jvm") {
        if (project.name in setOf("oracle", "probe")) {
            extensions.configure<SourceSetContainer> { named("main") { java.srcDir("../scenarios/java") } }
        }
        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
            if (project.name in setOf("oracle", "probe") && providers.gradleProperty("compiler").getOrElse("2.5.0") == "2.5.0") {
                compilerOptions.freeCompilerArgs.add("-Xcallable-references-to-contextual")
            }
            if (project.name != "scale") compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
        }
    }
}
