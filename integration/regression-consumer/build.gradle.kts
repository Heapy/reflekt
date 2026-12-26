plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
dependencies { implementation(project(":regression-lib")) }
kotlin.sourceSets.main {
    kotlin.srcDir("../regression/src/main/kotlin")
    kotlin.exclude("common/**")
}
application { mainClass = "regression.Suite" }

reflekt { dsl.set(true) }
