package io.heapy.reflekt.plugin

import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.analysis.IndexScope
import io.heapy.reflekt.plugin.analysis.IncrementalLookups
import io.heapy.reflekt.plugin.analysis.liteLiteral
import io.heapy.reflekt.plugin.diagnostics.CoverageReport
import io.heapy.reflekt.plugin.generation.IndexedCallGenerator
import io.heapy.reflekt.plugin.optimization.*
import io.heapy.reflekt.plugin.recognition.*
import io.heapy.reflekt.plugin.resolution.ReflectionResolver
import io.heapy.reflekt.plugin.resolution.Resolution
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.classOrNull

internal class ReflectionLowering(
    private val context: IrPluginContext, configuration: CompilerConfiguration, symbols: CompilerSymbols, index: IndexScope,
) : IrElementTransformerVoidWithContext() {
    private val rewriteStandard = configuration.get(rewriteReflection, true)
    private val disabled = configuration.get(disabledOptimizations, emptySet())
    private val recognizer = ReflectionRecognizer()
    private val resolver = ReflectionResolver(rewriteStandard) { symbols.liteAvailable }
    private val fusion = if (rewriteStandard && Optimization.MEMBER_LOOKUP_FUSION !in disabled)
        MemberLookupFusion(context, recognizer) else null
    private val specialize = QuerySpecialization(
        context, configuration, symbols, disabled, index, IncrementalLookups(context, configuration),
    )
    private val generator = IndexedCallGenerator(context, symbols, Optimization.DIRECT_INVOCATION !in disabled)
    val coverage = CoverageReport(configuration)

    override fun visitPropertyReference(expression: IrPropertyReference): IrExpression {
        expression.getter?.let(recognizer::recognize)?.let {
            coverage.record(currentFile, expression, resolver.reference(it))
        }
        return super.visitPropertyReference(expression)
    }

    override fun visitFunctionReference(expression: IrFunctionReference): IrExpression {
        val target = expression.symbol as? IrSimpleFunctionSymbol
        target?.let(recognizer::recognize)?.let {
            coverage.record(currentFile, expression, resolver.reference(it))
        }
        return super.visitFunctionReference(expression)
    }

    override fun visitCall(expression: IrCall): IrExpression {
        val scope = currentScope?.scope?.scopeOwnerSymbol ?: return super.visitCall(expression)
        val parent = currentDeclarationParent ?: return super.visitCall(expression)
        fusion?.analyze(expression)?.let { lookup ->
            val decision = resolver.resolve(lookup.operation, classReceiver = true)
            if (decision.resolution !is Resolution.Indexed) return@let
            if (lookup.receiver is IrClassReference && !lookup.lite) {
                specialize.optimize(lookup.access, lookup.operation, currentFile, scope, parent,
                    singleName = lookup.name ?: "<init>")?.let { return emit(lookup.access, it) }
            } else {
                val receiver = lookup.receiver.transform(this, null)
                coverage.record(currentFile, lookup.access, decision)
                return generator.singleMember(expression, receiver, lookup.name, lookup.lite, scope)
            }
        }
        val operation = recognizer.recognize(expression) ?: return super.visitCall(expression)
        val classReceiver = expression.arguments.firstOrNull()?.type?.classOrNull == context.irBuiltIns.kClassClass
        val decision = resolver.resolve(operation, classReceiver)
        if (decision.resolution is Resolution.Indexed && operation.surface == Surface.LITE) {
            recognizer.liteLiteral(expression)?.let { literal ->
                specialize.optimize(expression, operation, currentFile, scope, parent, literal)?.let { return emit(expression, it) }
            }
        }
        // Every remaining argument can contain arbitrary user code. Transform it exactly once.
        super.visitCall(expression)
        if (operation.surface == Surface.DSL || rewriteStandard && operation.surface == Surface.KOTLIN) {
            specialize.optimize(expression, operation, currentFile, scope, parent)?.let { return emit(expression, it) }
        }
        coverage.record(currentFile, expression, decision)
        return generator.lower(expression, scope, decision)
    }

    private fun emit(call: IrCall, replacement: Replacement): IrExpression {
        coverage.record(currentFile, call, replacement.decision)
        return replacement.expression
    }
}
