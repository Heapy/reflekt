package io.heapy.reflekt.plugin

import io.heapy.reflekt.Optimization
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
        IrGenerationExtension.registerExtension(if (configuration.get(portableKey, false)) Portable(configuration) else Discovery(configuration))
    }
}

internal enum class Mode { HYBRID, STRICT, REPORT }
internal val includesKey = CompilerConfigurationKey<Set<String>>("Index includes")
internal val portableKey = CompilerConfigurationKey<Boolean>("Generate a portable catalog")
internal val disabledOptimizations = CompilerConfigurationKey<Set<Optimization>>("Disabled Reflekt optimizations")
internal val modeKey = CompilerConfigurationKey<Mode>("Reflekt compilation mode")
internal val rewriteReflection = CompilerConfigurationKey<Boolean>("Rewrite static Kotlin reflection")

class Options : DevKitCLP {
    override val pluginOptions = listOf(
        CliOption("rewriteReflection", "true|false", "Lower kotlin.reflect calls", required = false),
        CliOption("indexIncludes", "names", "Pipe-separated declarations and package prefixes", required = false),
        CliOption("portable", "true|false", "Lower common catalog declarations", required = false),
        CliOption("disabledOptimizations", "names", "Pipe-separated optimization passes to bypass", required = false),
        CliOption("mode", "HYBRID|STRICT|REPORT", "Reflection fallback policy", required = false),
    )
    override fun processOption(option: AbstractCliOption, value: String, configuration: CompilerConfiguration) {
        when (option.optionName) {
            "rewriteReflection" -> configuration.put(rewriteReflection, value.toBooleanStrict())
            "indexIncludes" -> configuration.put(includesKey, value.split('|').toSet())
            "portable" -> configuration.put(portableKey, value.toBooleanStrict())
            "disabledOptimizations" -> configuration.put(disabledOptimizations,
                value.split('|').map(Optimization::valueOf).toSet())
            "mode" -> configuration.put(modeKey, Mode.valueOf(value))
            else -> error("Unknown Reflekt option ${option.optionName}")
        }
    }
}
