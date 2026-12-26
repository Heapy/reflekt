plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

application { mainClass = "minimal.MainKt" }

if (providers.gradleProperty("fullRuntime").isPresent) {
    reflekt { fallback.set(true) }
    tasks.named<JavaExec>("run") { args("full") }
}

reflekt { closedWorldMain.set(providers.gradleProperty("entryPoint").orElse("minimal.blocking.NoArgsKt")) }
tasks.register<JavaExec>("closedRun") {
    classpath = files(tasks.named("compileReflektBootstrap")) + sourceSets.main.get().runtimeClasspath
    mainClass = "ReflektBootstrap"
}
