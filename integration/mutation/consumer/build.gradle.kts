plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}

reflekt {
    indexIncludes.set(setOf("sample.Tuple", "sample.IndexedLeaf", "query.Outer"))
    mode.set(io.heapy.reflekt.ReflectionMode.REPORT)
    providers.gradleProperty("disabledPass").orNull?.let {
        disabledOptimizations.set(setOf(io.heapy.reflekt.Optimization.valueOf(it)))
    }
}
kotlin.compilerOptions.freeCompilerArgs.addAll("-Xverify-ir=error", "-P", "plugin:io.heapy.reflekt:traceDecisions=true")

// Keep the real Gradle plugin, compiler options and index tasks. Replace only its DevKit artifact.
val isolated = file(providers.gradleProperty("mutationJar").get())
configurations.configureEach {
    val configuration = name
    withDependencies {
        val replaced = filter { it.group == "io.heapy.reflekt" && it.name in setOf("reflekt-compiler", "reflekt-compiler-k250") }
        if (replaced.isNotEmpty()) {
            check(isolated.isFile && replaced.size == 1)
            removeAll(replaced)
            add(project.dependencies.create(files(isolated)))
            println("Mutation compiler $configuration $isolated")
        }
    }
}

val runtime = sourceSets.main.get().runtimeClasspath
tasks.register("mutationClasspath") {
    val output = layout.buildDirectory.file("runtime.txt").get().asFile
    dependsOn("classes")
    inputs.files(runtime)
    outputs.file(output)
    doLast { output.writeText(runtime.asPath) }
}
