plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}

if (providers.gradleProperty("minimal").isPresent) {
    reflekt { indexIncludes.set(setOf("shared.Remote", "shared.Handler")) }
}
