package io.heapy.reflekt.plugin

import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.analysis.*
import io.heapy.reflekt.plugin.diagnostics.*
import io.heapy.reflekt.plugin.generation.*
import io.heapy.reflekt.plugin.optimization.*
import io.heapy.reflekt.plugin.recognition.*
import io.heapy.reflekt.plugin.resolution.ReflectionResolver
import io.heapy.reflekt.plugin.resolution.Resolution
import io.heapy.reflekt.plugin.resolution.ResolvedCall
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrDeclarationWithName
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.classOrNull

internal class ReflectionLowering(
    private val context: IrPluginContext, configuration: CompilerConfiguration, symbols: CompilerSymbols, private val index: IndexScope,
    annotationAccessors: List<IrClass>,
) : IrElementTransformerVoidWithContext() {
    private val rewriteStandard = configuration.get(rewriteReflection, true)
    private val diagnosticLookups = configuration.get(modeKey, Mode.HYBRID) != Mode.HYBRID
    private val disabled = configuration.get(disabledOptimizations, emptySet())
    private val recognizer = ReflectionRecognizer(context.irBuiltIns.throwableClass.owner)
    private val resolver = ReflectionResolver(rewriteStandard) { symbols.links(currentFile).liteAvailable }
    private val fusion = if (rewriteStandard) MemberLookupFusion(context, recognizer) else null
    private val fuseMembers = Optimization.MEMBER_LOOKUP_FUSION !in disabled
    private val literals = LiteralAnalyzer(context, index, recognizer)
    private val lookups = index.lookups
    private val literalCalls = LiteralCallGenerator(context, symbols, index, lookups, annotationAccessors)
    private val generator = IndexedCallGenerator(context, symbols, Optimization.DIRECT_INVOCATION !in disabled)
    val coverage = CoverageReport(configuration)
    val references = if (Optimization.SHARED_REFERENCES in disabled) null else SharedReferences(context)

    // Explicit DSL lookups need the same public key as the generated index even when call() stays untouched.
    private fun IrDeclarationWithName.needsKey() = parent is IrFile && (rewriteStandard || index.included(this))

    override fun visitPropertyReference(expression: IrPropertyReference): IrExpression {
        expression.getter?.let(recognizer::recognize)?.let {
            coverage.record(currentFile, expression, resolver.reference(it))
        }
        val source = expression.symbol.owner
        if (source.needsKey()) expression.symbol = source.referenceTarget(context).symbol
        return super.visitPropertyReference(expression)
    }

    override fun visitFunctionReference(expression: IrFunctionReference): IrExpression {
        val target = expression.symbol as? IrSimpleFunctionSymbol
        target?.let(recognizer::recognize)?.let {
            coverage.record(currentFile, expression, resolver.reference(it))
        }
        val source = expression.reflectionTarget?.owner
        if (source != null && source.needsKey()) expression.reflectionTarget = source.referenceTarget(context).symbol
        return super.visitFunctionReference(expression)
    }

    // Both IR forms can reach the plugin before the JVM callable-reference lowering.
    override fun visitRichPropertyReference(expression: IrRichPropertyReference): IrExpression {
        val source = expression.reflectionTargetSymbol?.owner as? IrProperty
        if (source != null && source.needsKey()) expression.reflectionTargetSymbol = source.referenceTarget(context).symbol
        return super.visitRichPropertyReference(expression)
    }

    override fun visitRichFunctionReference(expression: IrRichFunctionReference): IrExpression {
        val target = expression.reflectionTargetSymbol?.owner
        if (target != null && target.needsKey()) expression.reflectionTargetSymbol = target.referenceTarget(context).symbol
        return super.visitRichFunctionReference(expression)
    }

    override fun visitCall(expression: IrCall): IrExpression {
        val scope = currentScope?.scope?.scopeOwnerSymbol ?: return super.visitCall(expression)
        val parent = currentDeclarationParent ?: return super.visitCall(expression)
        fusion?.analyze(expression)?.let { lookup ->
            fuse(expression, lookup, scope, parent)?.let { return it }
        }
        val operation = recognizer.recognize(expression) ?: return super.visitCall(expression)
        if (rewriteStandard && operation.rule == Rule.Standard && operation.signature.name == "get") {
            references?.read(expression, currentFile)
        }
        val target = analyzeLiteral(expression, operation)
        val decision = resolve(expression, operation, target)
        val plan = if (decision.resolution is Resolution.Indexed || decision.resolution == Resolution.Standard)
            target?.specialize(disabled) else null
        // Only the exact Lite class literal chain can be folded without visiting children.
        if (target != null && target.lite && plan != null) {
            literalCalls.generate(expression, decision, target, plan, currentFile, scope, parent)
                ?.let {
                    recordConsumed(expression.arguments.firstOrNull() as? IrCall)
                    return emit(expression, it)
                }
        }
        // Every remaining argument can contain arbitrary user code. Visit it exactly once.
        super.visitCall(expression)
        if (target != null && !target.lite && plan != null) {
            literalCalls.generate(expression, decision, target, plan, currentFile, scope, parent)
                ?.let { return emit(expression, it) }
        }
        coverage.record(currentFile, expression, decision)
        return generator.lower(expression, currentFile, scope, decision)
    }

    // A matched predicate or Lite conversion disappears from IR. Retain its own source decision
    // without transforming or re-evaluating the receiver.
    private fun recordConsumed(call: IrCall?) {
        if (call == null || !diagnosticLookups) return
        val operation = recognizer.recognize(call) ?: return
        coverage.record(currentFile, call, resolve(call, operation, analyzeLiteral(call, operation)))
    }

    private fun resolve(call: IrCall, operation: ReflectionOperation, target: LiteralTarget?): ResolvedCall {
        val classReceiver = call.arguments.firstOrNull()?.type?.classOrNull == context.irBuiltIns.kClassClass
        val decision = resolver.resolve(operation, classReceiver, target)
        // The coverage proof can depend on members even when no optimized code was emitted.
        if (diagnosticLookups && target?.origin == IndexOrigin.MODULE && target.needsMembers &&
            decision.resolution is Resolution.Indexed) {
            lookups.record(target, currentFile)
        }
        return decision
    }

    private fun analyzeLiteral(expression: IrCall, operation: ReflectionOperation): LiteralTarget? {
        if (operation.surface != Surface.DSL && !rewriteStandard) return null
        if (operation.surface != Surface.LITE) return literals.analyze(expression, operation, currentFile)
        val lite = if ((operation.rule as? Rule.Helper)?.literal == LiteralOperation.LITE_CLASS)
            expression.javaLiteral() else recognizer.liteLiteral(expression)
        return literals.analyze(expression, operation, currentFile, lite ?: return null)
    }

    private fun MemberLookup.literalPlan(target: LiteralTarget, route: Resolution.Indexed): Specialization? {
        // Literal analysis already rejected computed receivers and accepted exact Reflekt.classOf<T>().
        if (lite) return null
        // A reified sibling can prevent enumeration while the exact named member is still provable.
        val required = name != null && route.mayFallback
        if (!required && !fuseMembers) return null
        return target.specialize(disabled, requireSelection = required)
    }

    private fun fuse(
        expression: IrCall, lookup: MemberLookup, scope: IrSymbol, parent: IrDeclarationParent,
    ): IrExpression? {
        val target = analyzeLiteral(lookup.access, lookup.operation)
        val decision = resolve(lookup.access, lookup.operation, target)
        if (decision.resolution !is Resolution.Indexed) return null
        if (target != null) {
            lookup.literalPlan(target, decision.resolution)?.let { plan ->
                // A suspend or generic member may need the index even when its name is known.
                literalCalls.generate(lookup.access, decision, target, plan, currentFile, scope, parent,
                    singleName = lookup.name ?: "<init>", single = expression)?.let {
                    recordConsumed(lookup.receiver as? IrCall)
                    recordConsumed(lookup.read)
                    return emit(lookup.access, it)
                }
                // An absent or overloaded name can still be resolved by the complete literal collection.
                if (target.origin == IndexOrigin.UNINDEXED) return null
            }
        }
        if (!fuseMembers) return null
        recordConsumed(lookup.read)
        val receiver = lookup.receiver.transform(this, null)
        coverage.record(currentFile, lookup.access, decision)
        return generator.singleMember(expression, receiver, lookup.name, lookup.lite, scope, currentFile)
    }

    private fun emit(call: IrCall, replacement: Replacement): IrExpression {
        coverage.record(currentFile, call, replacement.decision)
        return replacement.expression
    }
}
