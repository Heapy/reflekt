plugins {
    kotlin("multiplatform")
    id("io.heapy.reflekt.portable")
    id("io.heapy.reflekt")
}

kotlin {
    jvm()
    sourceSets {
        commonMain { kotlin.srcDir("../../../portable/catalog/src/commonMain/kotlin") }
        jvmTest.dependencies { implementation(kotlin("test")) }
    }
}
