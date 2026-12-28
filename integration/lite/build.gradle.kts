import io.heapy.reflekt.ReflectionMode

plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
val native = providers.gradleProperty("nativeLite").isPresent
val trace = providers.gradleProperty("traceDecisions").isPresent
if (native) {
    dependencies {
        implementation("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
        implementation(kotlin("metadata-jvm"))
    }
}
if (trace) {
    kotlin.compilerOptions.freeCompilerArgs.addAll("-P", "plugin:io.heapy.reflekt:traceDecisions=true")
}
kotlin.sourceSets.main { kotlin.srcDir("../scenarios/numbers") }
application { mainClass = "lite.ExampleKt" }
reflekt {
    lite.set(!native)
    mode.set(providers.gradleProperty("policy").map { ReflectionMode.valueOf(it) }
        .orElse(if (native || trace) ReflectionMode.REPORT else ReflectionMode.HYBRID))
    rewriteReflection.set(providers.gradleProperty("rewrite").map(String::toBooleanStrict).orElse(true))
}
tasks.named<JavaExec>("run") {
    systemProperty("expectIndexed", !native && providers.gradleProperty("rewrite").getOrElse("true").toBooleanStrict())
}
