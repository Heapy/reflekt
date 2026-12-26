plugins {
    kotlin("jvm")
    id("io.heapy.reflekt") apply false
}

val engine = providers.gradleProperty("scaleEngine").get()
val lite = engine in setOf("lite", "reflektLite")
layout.buildDirectory.set(layout.projectDirectory.dir("build/$engine"))
if (engine.startsWith("reflekt")) {
    pluginManager.apply("io.heapy.reflekt")
    if (engine == "reflektNarrow") {
        extensions.configure<io.heapy.reflekt.ReflektExtension> {
            indexIncludes.set(setOf("perf.Sample"))
        }
    }
}

kotlin.sourceSets.main { kotlin.srcDir(if (lite) "src/lite/kotlin" else "src/full/kotlin") }
dependencies {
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

tasks.register("scaleClasspath") {
    val runtime = files(tasks.jar) + configurations.runtimeClasspath.get()
    val output = layout.buildDirectory.file("classpath.txt")
    inputs.files(runtime)
    outputs.file(output)
    doLast { output.get().asFile.writeText(runtime.asPath) }
}
