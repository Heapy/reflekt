plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    id("io.heapy.reflekt.portable")
    application
}

dependencies { implementation("io.heapy.reflekt:reflekt-portable-jvm:2.0.0-SNAPSHOT") }
application { mainClass = "joint.PlainKt" }
