plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}

reflekt { lite.set(true) }
kotlin.sourceSets.main { kotlin.srcDir("../concurrency/support") }
val payload = configurations.create("payloadJar") {
    isTransitive = false
    isCanBeConsumed = false
}
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    add(payload.name, project(":payload"))
}

val runtime = sourceSets.main.get().runtimeClasspath
tasks.register("classpaths") {
    dependsOn("classes", payload)
    val target = layout.buildDirectory
    doLast {
        target.file("host.cp").get().asFile.writeText(runtime.asPath)
        target.file("payload.cp").get().asFile.writeText(payload.singleFile.absolutePath)
    }
}
