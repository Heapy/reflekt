package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.*
import io.heapy.reflekt.plugin.generation.MemberGenerator
import io.heapy.reflekt.plugin.generation.callable
import io.heapy.reflekt.plugin.recognition.*
import io.heapy.reflekt.plugin.resolution.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.util.isSubtypeOfClass

internal data class Replacement(val expression: IrExpression, val decision: ResolvedCall)

/** Specializations construct a replacement without modifying the source call. Null preserves its resolved path. */
internal class QuerySpecialization(
    private val context: IrPluginContext, private val configuration: CompilerConfiguration,
    symbols: CompilerSymbols, private val disabled: Set<Optimization>, private val lookups: IncrementalLookups,
) {
    private val members = MemberGenerator(context, symbols)

    fun optimize(
        call: IrCall, operation: ReflectionOperation, file: IrFile, scope: IrSymbol, parent: IrDeclarationParent,
        lite: IrClassReference? = null, singleName: String? = null,
    ): Replacement? {
        val type = literalClass(call, operation, lite) ?: return null
        val rule = operation.rule
        val query = (rule as? Rule.ClassQuery)?.operation
        val action = (rule as? Rule.Helper)?.literal
        if (!type.canSpecialize(rule, query, action)) return null
        val builder = DeclarationIrBuilder(context, scope, call.startOffset, call.endOffset)
        if (Optimization.CONSTANT_FOLDING !in disabled) {
            builder.foldConstant(call, type, rule)?.let { constant ->
                lookups.record(type, file)
                return Replacement(constant, ResolvedCall(operation, Resolution.Constant))
            }
        }
        if (lite != null) return null
        val create = query == ClassOperation.CREATE_INSTANCE
        val ctor = if (create) constructor(type, call, file, operation.surface == Surface.DSL) else null
        val result = with(builder) {
            when {
                query?.emittedByMembers == true && Optimization.QUERY_SPECIALIZATION !in disabled ->
                    members.lower(this, parent, type, call, query, singleName = singleName)
                // A Java declaration has no Kotlin source provider. Its zero-argument constructor
                // is a required lowering even when shortening indexed invocations is disabled.
                ctor != null && (type.isFromJava() || Optimization.DIRECT_INVOCATION !in disabled) ->
                    irCallConstructor(ctor.symbol, emptyList())
                Optimization.DIRECT_INVOCATION in disabled -> null
                else -> direct(call, type, file, parent, rule, action, query)
            }
        } ?: return null
        lookups.record(type, file, query?.emittedByMembers == true || create || rule == Rule.Intrinsic.CONSTRUCTOR)
        return Replacement(result, ResolvedCall(operation, Resolution.Direct))
    }

    private fun IrClass.canSpecialize(rule: Rule, query: ClassOperation?, action: LiteralOperation?): Boolean {
        // Dependencies can be replaced without recompiling the consumer. Resolve their member
        // sets from their own generated provider instead of embedding an old collection here.
        if (query?.emittedByMembers == true && fileOrNull == null) return false
        if (isFromJava() && action == null && query != ClassOperation.CREATE_INSTANCE &&
            rule != Rule.Intrinsic.CLASS_OF && rule != Rule.Intrinsic.IS_INSTANCE) return false
        return true
    }

    private fun IrBuilderWithScope.direct(
        call: IrCall, type: IrClass, file: IrFile, parent: IrDeclarationParent, rule: Rule,
        action: LiteralOperation?, query: ClassOperation?,
    ): IrExpression? {
        val symbol = type.symbol
        return when {
            rule == Rule.Intrinsic.CLASS_OF ->
                IrClassReferenceImpl(startOffset, endOffset, call.type, symbol, symbol.starProjectedType)
            rule == Rule.Intrinsic.CONSTRUCTOR && type.typeParameters.isEmpty() ->
                factory(type, call)?.let { callable(this@QuerySpecialization.context, parent, it) }
            rule == Rule.Intrinsic.IS_INSTANCE -> irIs(call.arguments[1]!!, symbol.starProjectedType)
            action == LiteralOperation.CAST -> members.cast(this, type, call)
            action == LiteralOperation.SAFE_CAST -> typeOperator(
                call.type, call.arguments[1]!!, IrTypeOperator.SAFE_CAST, symbol.starProjectedType,
            )
            action == LiteralOperation.SUBCLASS || action == LiteralOperation.SUPERCLASS -> {
                val other = (call.arguments[1] as? IrClassReference)?.symbol as? IrClassSymbol ?: return null
                lookups.record(other.owner, file)
                irBoolean(if (action == LiteralOperation.SUBCLASS) symbol.isSubtypeOfClass(other) else other.isSubtypeOfClass(symbol))
            }
            query == ClassOperation.OBJECT_INSTANCE -> if (type.kind == ClassKind.OBJECT)
                irGetObjectValue(type.defaultType, symbol) else irNull(call.type)
            else -> null
        }
    }

    @OptIn(org.jetbrains.kotlin.config.MessageCollectorAccess::class)
    private fun constructor(type: IrClass, call: IrCall, source: IrFile, strict: Boolean): IrConstructor? {
        if (type.typeParameters.isNotEmpty()) return null
        val constructor = type.constructors.singleOrNull { candidate ->
            candidate.parameters.all { it.defaultValue != null }
        }
        if (constructor == null || constructor.visibility != DescriptorVisibilities.PUBLIC ||
            type.kind != ClassKind.CLASS || type.modality in setOf(Modality.ABSTRACT, Modality.SEALED) || type.isInner) {
            if (strict) {
                val file = source.fileEntry
                configuration.messageCollector.report(
                    CompilerMessageSeverity.ERROR,
                    "Reflekt requires one public constructor with no required parameters for ${type.name}",
                    CompilerMessageLocation.create(file.name, file.getLineNumber(call.startOffset) + 1,
                        file.getColumnNumber(call.startOffset) + 1, null),
                )
            }
            return null
        }
        return constructor
    }

    private fun factory(type: IrClass, call: IrCall): IrConstructor? {
        val signature = call.type as? IrSimpleType ?: return null
        val parameters = signature.arguments.dropLast(1).map { it.typeOrNull ?: return null }
        if (signature.classOrNull != context.irBuiltIns.functionN(parameters.size).symbol) return null
        val target = type.constructors.singleOrNull {
            it.visibility == DescriptorVisibilities.PUBLIC && it.parameters.map { p -> p.type } == parameters
        } ?: return null
        return target
    }
}
