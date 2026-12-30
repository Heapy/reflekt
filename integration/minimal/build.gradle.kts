plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

application { mainClass = "minimal.MainKt" }
tasks.named<JavaExec>("run") {
    val off = providers.gradleProperty("disabledOptimizations").getOrElse("").split(",")
    systemProperty("sharedReferences", "all" !in off && "SHARED_REFERENCES" !in off)
}

if (providers.gradleProperty("fullRuntime").isPresent) {
    reflekt { fallback.set(true) }
    tasks.named<JavaExec>("run") { args("full") }
}

if (providers.gradleProperty("archives").isPresent) {
    dependencies { runtimeOnly(files("build/archives/app.JAR", "build/archives/feature.zip")) }
}
reflekt { closedWorldMain.set(providers.gradleProperty("entryPoint").orElse("minimal.blocking.NoArgsKt")) }
tasks.register<JavaExec>("closedRun") {
    classpath = files(tasks.named("compileReflektBootstrap")) + sourceSets.main.get().runtimeClasspath
    mainClass = "ReflektBootstrap"
}
