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
