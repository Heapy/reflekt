plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    id("io.heapy.reflekt.portable")
    application
}

kotlin.sourceSets.main { kotlin.srcDir("../../../portable/catalog/src/commonMain/kotlin") }
application { mainClass = "joint.PlainKt" }
