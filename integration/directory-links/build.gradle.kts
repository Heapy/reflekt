plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

// Keep only the four explicitly contributed files in the real linker task.
reflekt { indexIncludes.set(setOf("other.*")) }
application { mainClass = "links.DiscoverKt" }

val optionalRuntime = configurations.create("optionalRuntime") { isCanBeConsumed = false }
dependencies {
    compileOnly(project(":foreign"))
    add(optionalRuntime.name, project(":foreign"))
}

tasks.register<JavaExec>("withForeign") {
    classpath(sourceSets.main.get().runtimeClasspath, optionalRuntime)
    mainClass.set(application.mainClass)
    args("present")
}
