plugins {
    kotlin("jvm")
    id("org.jetbrains.reflekt")
    application
}
dependencies { implementation(project(":lib")) }
application { mainClass = "demo.MainKt" }
