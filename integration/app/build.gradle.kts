plugins {
    kotlin("jvm")
    id("org.jetbrains.reflekt")
    application
}
dependencies { implementation(project(":lib")) }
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
