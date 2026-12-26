plugins {
    kotlin("multiplatform") apply false
    kotlin("jvm") apply false
    id("io.heapy.reflekt") apply false
    id("io.heapy.reflekt.portable") apply false
}

if (providers.gradleProperty("strict").isPresent) {
    subprojects {
        plugins.withId("io.heapy.reflekt") {
            extensions.configure<io.heapy.reflekt.ReflektExtension> {
                mode.set(io.heapy.reflekt.ReflectionMode.STRICT)
            }
        }
    }
}
