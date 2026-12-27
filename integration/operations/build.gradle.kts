plugins {
    kotlin("jvm") apply false
    id("io.heapy.reflekt") apply false
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    val lite = name.startsWith("lite")
    val dsl = name.startsWith("dsl")
    val plain = name.endsWith("Original")
    if (plain) {
        dependencies {
            if (lite) {
                "implementation"("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
                "implementation"(kotlin("metadata-jvm"))
            } else {
                "implementation"(kotlin("reflect"))
            }
        }
    } else {
        apply(plugin = "io.heapy.reflekt")
        extensions.configure<io.heapy.reflekt.ReflektExtension> {
            this.lite.set(lite)
            this.dsl.set(dsl)
            disabledOptimizations.set(providers.gradleProperty("disabled").map { setting ->
                setting.split(",").map { io.heapy.reflekt.Optimization.valueOf(it) }.toSet()
            }.orElse(emptySet()))
            mode.set(providers.gradleProperty("policy").map { io.heapy.reflekt.ReflectionMode.valueOf(it) }
                .orElse(io.heapy.reflekt.ReflectionMode.REPORT))
        }
    }

    extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
        compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
        if (!plain) compilerOptions.freeCompilerArgs.addAll("-P", "plugin:io.heapy.reflekt:traceDecisions=true")
        sourceSets.named("main") { kotlin.setSrcDirs(listOf("../src/common", "../src/" + project.name.removeSuffix("Original"))) }
    }
    val runtime = extensions.getByType<SourceSetContainer>().getByName("main").runtimeClasspath
    tasks.register("writeClasspath") {
        dependsOn("classes")
        inputs.files(runtime)
        val output = layout.buildDirectory.file("classpath.txt")
        outputs.file(output)
        doLast { output.get().asFile.writeText(runtime.asPath) }
    }
}
