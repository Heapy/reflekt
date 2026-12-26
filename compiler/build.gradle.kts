import org.jetbrains.kotlin.compiler.plugin.devkit.BetaAndRc

plugins {
    kotlin("multiplatform")
    pluginDevKit("compiler-plugin")
}
pluginDevKit {
    cliVersions(min = "2.4.21", max = "2.5.0", betaAndRc = BetaAndRc.NONE)
    componentRegistrar = "org.jetbrains.reflekt.plugin.Registrar"
    commandLineProcessor = "org.jetbrains.reflekt.plugin.Options"
}

kotlin {
    jvmToolchain(17)
    sourceSets.commonMain { kotlin.srcDir("../shared") }
}
