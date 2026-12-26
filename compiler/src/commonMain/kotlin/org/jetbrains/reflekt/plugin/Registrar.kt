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

internal val rewriteReflection = CompilerConfigurationKey<Boolean>("Rewrite static Kotlin reflection")

class Options : DevKitCLP {
    override val pluginOptions = listOf(
        CliOption("rewriteReflection", "true|false", "Lower literal kotlin.reflect calls", required = false)
    )
    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
        require(option.optionName == "rewriteReflection") { "Unknown Reflekt option ${option.optionName}" }
        configuration.put(rewriteReflection, value.toBooleanStrict())
    }
}
