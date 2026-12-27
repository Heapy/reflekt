plugins {
    kotlin("jvm")
    application
}

dependencies {
    implementation("io.heapy.reflekt:reflekt-fallback:2.0.0-SNAPSHOT")
    runtimeOnly(kotlin("reflect"))
}

application { mainClass = "provider.FallbackKt" }
