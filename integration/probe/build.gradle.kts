plugins {
    kotlin("jvm")
    id("org.jetbrains.reflekt")
    application
}
kotlin.sourceSets.main { kotlin.srcDir("../scenarios") }
application { mainClass = "cases.ScenariosKt" }
configurations.runtimeClasspath { exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect") }

reflekt {
    mode.set(providers.gradleProperty("policy").map { org.jetbrains.reflekt.ReflectionMode.valueOf(it) }
        .orElse(org.jetbrains.reflekt.ReflectionMode.HYBRID))
}
