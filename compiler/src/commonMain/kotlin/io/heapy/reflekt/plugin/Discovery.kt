package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.analysis.FileAnalyzer
import io.heapy.reflekt.plugin.generation.IndexGenerator
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment

internal class Discovery(private val configuration: CompilerConfiguration) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val symbols = CompilerSymbols(pluginContext)
        if (!symbols.compatible(configuration)) return
        val files = FileAnalyzer(configuration.get(includesKey, emptySet()))
        val plans = moduleFragment.files.mapNotNull(files::analyze)
        val lowering = ReflectionLowering(pluginContext, configuration, symbols)
        moduleFragment.transformChildren(lowering, null)
        lowering.coverage.finish()

        val generator = IndexGenerator(pluginContext, symbols, configuration.get(disabledOptimizations, emptySet()))
        for (plan in plans) generator.generate(plan, moduleFragment.name.asString())
    }
}
