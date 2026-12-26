plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
}
kotlin.sourceSets.main { kotlin.srcDir("../regression/src/main/kotlin/common") }
