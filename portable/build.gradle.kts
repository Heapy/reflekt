import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension
import org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnRootExtension

plugins { kotlin("multiplatform") apply false }

val locks = layout.projectDirectory.dir("kotlin-js-store/${getKotlinPluginVersion()}")
plugins.withType<YarnPlugin> {
    rootProject.extensions.configure<YarnRootExtension> {
        lockFileDirectoryProperty.set(locks)
        // The test runner's generated package.json cannot be updated in the lock directory.
        resolution("minimatch", "11.0.27")
    }
}
plugins.withType<WasmYarnPlugin> {
    rootProject.extensions.configure<WasmYarnRootExtension> { lockFileDirectoryProperty.set(locks.dir("wasm")) }
}

subprojects {
    plugins.withId("org.jetbrains.kotlin.multiplatform") {
        extensions.configure<KotlinMultiplatformExtension> {
            jvm { }
            js { nodejs() }
            @OptIn(ExperimentalWasmDsl::class)
            wasmJs { nodejs() }
            linuxX64()
            macosArm64()
            iosArm64()
            iosSimulatorArm64()
        }
    }
}
