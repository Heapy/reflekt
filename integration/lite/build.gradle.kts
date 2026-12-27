plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
if (providers.gradleProperty("nativeLite").isPresent) {
    reflekt { mode.set(io.heapy.reflekt.ReflectionMode.REPORT) }
    dependencies {
        implementation("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
        implementation(kotlin("metadata-jvm"))
    }
} else {
    reflekt { lite.set(true) }
}
if (providers.gradleProperty("traceDecisions").isPresent) {
    reflekt { mode.set(io.heapy.reflekt.ReflectionMode.REPORT) }
    kotlin.compilerOptions.freeCompilerArgs.addAll("-P", "plugin:io.heapy.reflekt:traceDecisions=true")
}
application { mainClass = "lite.ExampleKt" }
reflekt { rewriteReflection.set(providers.gradleProperty("rewrite").map(String::toBooleanStrict).orElse(true)) }
tasks.named<JavaExec>("run") {
    val native = providers.gradleProperty("nativeLite").isPresent
    systemProperty("expectIndexed", !native && providers.gradleProperty("rewrite").getOrElse("true").toBooleanStrict())
}
