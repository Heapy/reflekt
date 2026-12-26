plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
application { mainClass = "regression.Suite" }

reflekt { dsl.set(true) }
