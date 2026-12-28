plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}

reflekt {
    mode.set(io.heapy.reflekt.ReflectionMode.REPORT)
    closedWorldMain.set("dexsample.AppKt")
}

val compiler = providers.gradleProperty("compiler").get()
configurations.matching { it.name in setOf("compileClasspath", "runtimeClasspath") }.configureEach {
    resolutionStrategy.force("org.jetbrains.kotlin:kotlin-stdlib:$compiler", "org.jetbrains.kotlin:kotlin-reflect:$compiler")
}
// The monolith exported Full as an API dependency.
configurations.runtimeClasspath { exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect") }

tasks.register<Sync>("dexClasspath") {
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(tasks.named("compileReflektBootstrap")) { include("ReflektBootstrap.class") }
    from(tasks.jar)
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("program"))
}
