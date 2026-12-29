package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.analysis.FileAnalyzer
import io.heapy.reflekt.plugin.analysis.IncrementalFacts
import io.heapy.reflekt.plugin.analysis.IndexScope
import io.heapy.reflekt.plugin.diagnostics.Mode
import io.heapy.reflekt.plugin.diagnostics.modeKey
import io.heapy.reflekt.plugin.generation.IndexGenerator
import io.heapy.reflekt.plugin.generation.shareAnnotationQuotes
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.symbols.RuntimeMismatch
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.MessageCollectorAccess
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.util.file

@OptIn(MessageCollectorAccess::class)
internal inline fun CompilerConfiguration.reportRuntimeMismatch(lower: () -> Unit) {
    try {
        lower()
    } catch (failure: RuntimeMismatch) {
        messageCollector.report(CompilerMessageSeverity.ERROR, failure.message.orEmpty())
    }
}

internal class Discovery(private val configuration: CompilerConfiguration) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val symbols = CompilerSymbols(pluginContext)
        if (!symbols.compatible(configuration)) return
        configuration.reportRuntimeMismatch { generate(moduleFragment, pluginContext, symbols) }
    }

    private fun generate(
        moduleFragment: IrModuleFragment, pluginContext: IrPluginContext, symbols: CompilerSymbols,
    ) {
        val scope = IndexScope(configuration.get(includesKey, emptySet()), configuration, pluginContext)
        val facts = IncrementalFacts(pluginContext, configuration.get(modeKey, Mode.HYBRID) != Mode.HYBRID)
        val files = FileAnalyzer(scope, facts)
        val plans = moduleFragment.files.mapNotNull(files::analyze)
        val lowering = ReflectionLowering(pluginContext, configuration, symbols, scope, files.annotationAccessors)
        moduleFragment.transformChildren(lowering, null)
        lowering.coverage.finish()

        val disabled = configuration.get(disabledOptimizations, emptySet())
        val generator = IndexGenerator(pluginContext, symbols, scope, disabled, lowering.references)
        for (plan in plans) generator.generate(plan, moduleFragment.name.asString())
        // A provider and a literal use in the same file can share the same implementation.
        for (type in symbols.generatedAnnotations()) type.file.declarations.add(type)
        shareAnnotationQuotes(pluginContext, symbols.annotationQuotes)
    }
}
