import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

plugins { kotlin("multiplatform") apply false }

subprojects {
    plugins.withId("org.jetbrains.kotlin.multiplatform") {
        extensions.configure<KotlinMultiplatformExtension> {
            jvm { }
            js { nodejs() }
            wasmJs { nodejs() }
            linuxX64()
            macosArm64()
            iosArm64()
            iosSimulatorArm64()
        }
    }
}
