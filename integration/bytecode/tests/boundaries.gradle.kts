plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

reflekt { dsl.set(true) }
application {
    mainClass = "limits.MainKt"
    applicationDefaultJvmArgs = listOf("-Xverify:all")
}

val release = rootProject.file("../../gradle.properties").readLines().single { it.startsWith("version=") }.substringAfter("=")
dependencies {
    testImplementation("io.heapy.reflekt:reflekt-gradle-plugin:$release") { isTransitive = false }
    testRuntimeOnly("org.ow2.asm:asm:9.9.1")
}
tasks.register<JavaExec>("checkDirectories") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "limits.check.DirectoryChecks"
    jvmArgs("-Xverify:all")
    args(layout.buildDirectory.dir("classes/kotlin/main").get(), layout.buildDirectory.dir("links").get())
}
