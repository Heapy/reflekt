plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

reflekt { fallback.set(true) }

dependencies {
    implementation("org.openjdk.jmh:jmh-core:1.37")
    annotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:1.37")
    implementation("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
    implementation(kotlin("metadata-jvm"))
}

application { mainClass = "org.openjdk.jmh.Main" }

tasks.register("benchmarkClasspath") {
    dependsOn("classes")
    val runtime = sourceSets.main.get().runtimeClasspath
    val file = layout.buildDirectory.file("classpath.txt")
    inputs.files(runtime)
    outputs.file(file)
    doLast { file.get().asFile.writeText(runtime.asPath) }
}
