plugins {
    kotlin("multiplatform")
    id("io.heapy.reflekt.portable")
}
kotlin {
    sourceSets {
        commonMain.dependencies { implementation(project(":catalog")) }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
