plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

dependencies { compileOnly(project(":foreign")) }
application { mainClass = "optional.MainKt" }

reflekt { dsl.set(true) }
