plugins {
    kotlin("jvm")
    id("io.heapy.reflekt") apply false
}

val engine = providers.gradleProperty("engine").get()
require(engine in setOf("full", "lite", "reflekt", "reflektLite", "reflektFull"))
val lite = engine == "lite" || engine == "reflektLite"
layout.buildDirectory.set(layout.projectDirectory.dir("build/$engine"))
if (engine.startsWith("reflekt")) pluginManager.apply("io.heapy.reflekt")

kotlin.sourceSets.main { kotlin.srcDir(if (lite) "src/lite/kotlin" else "src/full/kotlin") }
if (providers.gradleProperty("dispatch").isPresent) {
    kotlin.sourceSets.main { kotlin.srcDir("src/dispatch/kotlin") }
    sourceSets.main { java.srcDir("src/dispatch/java") }
}
val matrix = providers.gradleProperty("matrix").orNull
if (matrix != null) {
    require(matrix in setOf("receivers", "calls", "discovery", "passes"))
    val variants = if (matrix != "calls") listOf(matrix)
        else listOf("calls", if (lite) "callsLite" else "callsFull")
    for (variant in variants) {
        kotlin.sourceSets.main { kotlin.srcDir("src/$variant/kotlin") }
        sourceSets.main { java.srcDir("src/$variant/java") }
    }
    if (matrix == "discovery") {
        extensions.configure<io.heapy.reflekt.ReflektExtension> { dsl.set(true) }
    }
}
dependencies {
    implementation("org.openjdk.jmh:jmh-core:1.37")
    annotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:1.37")
    if (engine == "full") implementation(kotlin("reflect"))
    if (engine == "lite") {
        implementation("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
        implementation(kotlin("metadata-jvm"))
    }
}
if (engine == "reflektLite") {
    extensions.configure<io.heapy.reflekt.ReflektExtension> { this.lite.set(true) }
}
if (engine == "reflektFull") {
    extensions.configure<io.heapy.reflekt.ReflektExtension> { fallback.set(true) }
}

// Use the packaged JAR, including any generated service descriptor, for both measurements.
tasks.register("benchmarkClasspath") {
    val runtime = files(tasks.jar) + configurations.runtimeClasspath.get()
    val destination = layout.buildDirectory.file("classpath.txt")
    inputs.files(runtime)
    outputs.file(destination)
    doLast { destination.get().asFile.writeText(runtime.asPath) }
}
