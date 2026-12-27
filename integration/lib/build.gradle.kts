plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}

if (providers.gradleProperty("minimal").isPresent) {
    reflekt { indexIncludes.set(setOf("shared.Remote", "shared.Handler")) }
}

// Warm the first compilation's dependencies during isolated Gradle help, before any task can fail.
if (providers.gradleProperty("preflightCompile").isPresent) {
    afterEvaluate { configurations.getByName("compileClasspath").resolve() }
}
