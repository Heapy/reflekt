plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
    implementation(kotlin("metadata-jvm"))
}
application { mainClass = "lite.ExampleKt" }
configurations.runtimeClasspath { exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect") }
reflekt { rewriteReflection.set(providers.gradleProperty("rewrite").map(String::toBooleanStrict).orElse(true)) }
tasks.named<JavaExec>("run") {
    systemProperty("expectIndexed", providers.gradleProperty("rewrite").getOrElse("true"))
}
