plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    id("io.heapy.reflekt.portable")
    application
}

if (providers.gradleProperty("invalidRoots").isPresent) {
    kotlin.sourceSets.getByName("main").kotlin.srcDir("src/invalidRoots")
}

dependencies { implementation("io.heapy.reflekt:reflekt-portable-jvm:2.0.0-SNAPSHOT") }
application { mainClass = "joint.PlainKt" }
