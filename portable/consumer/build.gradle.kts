plugins {
    kotlin("multiplatform")
    id("org.jetbrains.reflekt.portable")
}
kotlin {
    sourceSets {
        commonMain.dependencies { implementation(project(":catalog")) }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
