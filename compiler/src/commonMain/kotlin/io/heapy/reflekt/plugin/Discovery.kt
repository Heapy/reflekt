package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.analysis.FileAnalyzer
import io.heapy.reflekt.plugin.analysis.IncrementalFacts
import io.heapy.reflekt.plugin.analysis.IndexScope
import io.heapy.reflekt.plugin.generation.IndexGenerator
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment

internal class Discovery(private val configuration: CompilerConfiguration) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val symbols = CompilerSymbols(pluginContext)
        if (!symbols.compatible(configuration)) return
        val scope = IndexScope(configuration.get(includesKey, emptySet()), configuration)
        val facts = IncrementalFacts(pluginContext, configuration.get(modeKey, Mode.HYBRID) != Mode.HYBRID)
        val files = FileAnalyzer(scope, facts)
        val plans = moduleFragment.files.mapNotNull(files::analyze)
        val lowering = ReflectionLowering(pluginContext, configuration, symbols, scope)
        moduleFragment.transformChildren(lowering, null)
        lowering.coverage.finish()

        val generator = IndexGenerator(pluginContext, symbols, configuration.get(disabledOptimizations, emptySet()))
        for (plan in plans) generator.generate(plan, moduleFragment.name.asString())
    }
}
