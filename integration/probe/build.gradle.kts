plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
kotlin.sourceSets.main { kotlin.srcDir("../scenarios") }
application { mainClass = "cases.ScenariosKt" }
configurations.runtimeClasspath { exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect") }

reflekt {
    mode.set(providers.gradleProperty("policy").map { io.heapy.reflekt.ReflectionMode.valueOf(it) }
        .orElse(io.heapy.reflekt.ReflectionMode.HYBRID))
}
