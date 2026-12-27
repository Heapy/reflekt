plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}

reflekt {
    dsl.set(true)
    mode.set(io.heapy.reflekt.ReflectionMode.valueOf(providers.gradleProperty("policy").get()))
}
dependencies { compileOnly(project(":external")) }
kotlin {
    compilerOptions.freeCompilerArgs.addAll("-Xverify-ir=error", "-P", "plugin:io.heapy.reflekt:traceDecisions=true")
    if (providers.gradleProperty("risk").isPresent) sourceSets.main { kotlin.srcDir("risk") }
}
val dependenciesOnly = configurations.runtimeClasspath
tasks.register<Sync>("bundle") {
    from(tasks.named("jar"))
    from(dependenciesOnly)
    into(layout.buildDirectory.dir("bundle"))
}
