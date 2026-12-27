plugins {
    kotlin("multiplatform")
    id("io.heapy.reflekt.portable")
}
kotlin {
    sourceSets {
        commonMain.dependencies {
            if (providers.gradleProperty("published").isPresent) {
                implementation("io.heapy.reflekt:reflekt-portable:2.0.0-SNAPSHOT")
            } else {
                implementation(project(":catalog"))
            }
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
