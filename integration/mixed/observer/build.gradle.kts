plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    id("io.heapy.reflekt.portable")
    application
}

val typedMarker = providers.gradleProperty("typedMarker").isPresent
dependencies {
    implementation(project(":marked"))
    if (providers.gradleProperty("withMarkers").isPresent) implementation(project(":markers"))
    implementation("io.heapy.reflekt:reflekt-portable-jvm:2.0.0-SNAPSHOT")
}
kotlin.sourceSets.main {
    if (typedMarker) kotlin.srcDir("src/present")
    if (providers.gradleProperty("missingRetained").isPresent) kotlin.srcDir("src/retained")
}
reflekt { mode.set(io.heapy.reflekt.ReflectionMode.valueOf(providers.gradleProperty("catalogMode").get())) }
application { mainClass = if (typedMarker) "typed.RunKt" else "observer.ObserveKt" }
