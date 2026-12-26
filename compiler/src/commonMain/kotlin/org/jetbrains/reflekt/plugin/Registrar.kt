package org.jetbrains.reflekt.plugin

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.compiler.plugin.AbstractCliOption
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.config.CompilerConfigurationKey
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.devkit.DevKitCLP
import org.jetbrains.kotlin.compiler.plugin.devkit.DevKitComponentRegistrar
import org.jetbrains.kotlin.config.CompilerConfiguration

class Registrar : DevKitComponentRegistrar {
    override fun CompilerPluginRegistrar.ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        IrGenerationExtension.registerExtension(Discovery(configuration))
    }
}

internal enum class Mode { HYBRID, STRICT, REPORT }
internal val modeKey = CompilerConfigurationKey<Mode>("Reflekt compilation mode")
internal val rewriteReflection = CompilerConfigurationKey<Boolean>("Rewrite static Kotlin reflection")

class Options : DevKitCLP {
    override val pluginOptions = listOf(
        CliOption("rewriteReflection", "true|false", "Lower kotlin.reflect calls", required = false),
        CliOption("mode", "HYBRID|STRICT|REPORT", "Reflection fallback policy", required = false),
    )
    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
        when (option.optionName) {
            "rewriteReflection" -> configuration.put(rewriteReflection, value.toBooleanStrict())
            "mode" -> configuration.put(modeKey, Mode.valueOf(value))
            else -> error("Unknown Reflekt option ${option.optionName}")
        }
    }
}
