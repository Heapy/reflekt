plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
dependencies {
    implementation(project(":lib"))
    implementation(project(":foreign"))
}
application { mainClass = "demo.MainKt" }

tasks.register<JavaExec>("withoutReflect") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "demo.FastPathKt"
}

reflekt {
    rewriteReflection.set(providers.gradleProperty("rewrite").map(String::toBooleanStrict).orElse(true))
}

if (providers.gradleProperty("fallback").orNull == "false") {
    configurations.runtimeClasspath {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
    }
}

reflekt { closedWorldMain.set("demo.Closed") }
tasks.register<JavaExec>("closedRun") {
    classpath = files(tasks.named("compileReflektBootstrap")) + sourceSets.main.get().runtimeClasspath
    mainClass = "ReflektBootstrap"
}

tasks.register<JavaExec>("examples") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "examples.ExamplesKt"
}

// Use exactly the same application classes for R8, Native Image and the JVM smoke test.
tasks.register<Sync>("closedClasspath") {
    from(tasks.named("compileReflektBootstrap"))
    from(tasks.jar)
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("closed"))
}

if (providers.gradleProperty("minimal").isPresent) {
    reflekt { indexIncludes.set(setOf("demo.User", "demo.Local")) }
}
