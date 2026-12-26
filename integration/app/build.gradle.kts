plugins {
    kotlin("jvm")
    id("org.jetbrains.reflekt")
    application
}
dependencies { implementation(project(":lib")) }
application { mainClass = "demo.MainKt" }

tasks.register<JavaExec>("withoutReflect") {
    classpath = sourceSets.main.get().runtimeClasspath.filter { !it.name.startsWith("kotlin-reflect-") }
    mainClass = "demo.FastPathKt"
}

reflekt { rewriteReflection.set(providers.gradleProperty("rewrite").map(String::toBooleanStrict).orElse(true)) }
