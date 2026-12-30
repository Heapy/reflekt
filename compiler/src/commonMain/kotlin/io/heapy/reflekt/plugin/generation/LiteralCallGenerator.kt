package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.model.CLASS_ANNOTATION_MASK
import io.heapy.reflekt.model.CLASS_NESTED_ANNOTATIONS
import io.heapy.reflekt.model.CLASS_SIGNATURE_ANNOTATIONS
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.symbols.enumValue
import io.heapy.reflekt.plugin.analysis.AnnotationReaders
import io.heapy.reflekt.plugin.analysis.IncrementalLookups
import io.heapy.reflekt.plugin.analysis.IndexScope
import io.heapy.reflekt.plugin.analysis.LiteralTarget
import io.heapy.reflekt.plugin.optimization.Specialization
import io.heapy.reflekt.plugin.optimization.Specialization.*
import io.heapy.reflekt.plugin.resolution.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrThrowImpl
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal data class Replacement(val expression: IrExpression, val decision: ResolvedCall)

/** A failed emission leaves the original tree untouched and keeps its resolved route. */
internal class LiteralCallGenerator(
    private val context: IrPluginContext, private val symbols: CompilerSymbols,
    index: IndexScope, private val lookups: IncrementalLookups, annotationAccessors: AnnotationReaders,
) {
    private val members = MemberGenerator(context, symbols, index)
    private val accessors = AnnotationAccessors(context, symbols, index, members, annotationAccessors.values)
    private val headers = NestedAnnotationReaders(context, symbols, index, annotationAccessors.nested)

    fun generate(
        call: IrCall, decision: ResolvedCall, target: LiteralTarget, plan: Specialization,
        file: IrFile, scope: IrSymbol, parent: IrDeclarationParent, singleName: String? = null, single: IrCall? = null,
    ): Replacement? {
        val builder = DeclarationIrBuilder(context, scope, call.startOffset, call.endOffset)
        val type = target.type
        val symbol = type.symbol
        // Removing the member that prevented specialization must invalidate this call too.
        lookups.record(target, file, includeAncestors = plan == LIVE_PARENTS || plan == UNINDEXED_MEMBERS)
        val result = with(builder) {
            when (plan) {
                is Constant -> emitConstant(call, plan)
                MEMBERS, UNINDEXED_MEMBERS -> lowerMembers(target, parent, call, plan, singleName, single)
                LIVE_PARENTS -> members.parents.live(this, parent, type, requireNotNull(target.query))
                DENIED_CONSTRUCT -> {
                    val error = irCallConstructor(symbols.illegalAccess, emptyList()).apply {
                        arguments[0] = irString("Cannot access the constructor of ${type.fqNameWhenAvailable}")
                    }
                    IrThrowImpl(startOffset, endOffset, context.irBuiltIns.nothingType, error)
                }
                CONSTRUCT, DEPENDENCY_CONSTRUCT -> {
                    val direct = if (target.invalidDependency) {
                        irCall(context.irBuiltIns.illegalArgumentExceptionSymbol).apply {
                            arguments[0] = irString("Expected one constructor with no required parameters for class ${type.fqNameWhenAvailable}")
                        }
                    } else irBlock {
                        val ctor = requireNotNull(target.constructor)
                        +prepareConstruction(ctor, symbols)
                        +invocationBoundary(parent, irCallConstructor(ctor.symbol, emptyList()), symbols.links(file))
                    }
                    if (plan == CONSTRUCT) direct else dependencyChoice(file, type, direct, call.type) { token ->
                        indexedClassValue(symbols.links(file), irGet(token), ClassOperation.CREATE_INSTANCE, call.type)
                    }
                }
                FACTORY, DEPENDENCY_FACTORY -> {
                    val constructor = requireNotNull(target.constructor)
                    val direct = callable(this@LiteralCallGenerator.context, parent, constructor, symbols, constructor)
                    if (plan == FACTORY) direct else dependencyChoice(file, type, direct, call.type) { call }
                }
                CLASS_OF -> IrClassReferenceImpl(startOffset, endOffset, call.type, symbol, symbol.starProjectedType)
                IS_INSTANCE -> irIs(call.arguments[1]!!, symbol.starProjectedType)
                SAFE_CAST -> typeOperator(call.type, call.arguments[1]!!, IrTypeOperator.SAFE_CAST, symbol.starProjectedType)
                SINGLETON -> if (type.kind == ClassKind.OBJECT) irGetObjectValue(type.defaultType, symbol) else irNull(call.type)
            }
        } ?: return null
        return builder.replacement(result, file, target, plan, decision)
    }

    private fun IrBuilderWithScope.replacement(
        result: IrExpression, file: IrFile, target: LiteralTarget, plan: Specialization, decision: ResolvedCall,
    ): Replacement {
        val nested = headers.call(this, file, target)
        val lookup = target.annotationLookup and if (nested == null) -1 else
            (CLASS_NESTED_ANNOTATIONS or CLASS_SIGNATURE_ANNOTATIONS).inv()
        val prepare = lookup and CLASS_ANNOTATION_MASK != 0
        val guarded = if (!prepare && nested == null) result else irBlock(resultType = result.type) {
            if (prepare) +irCall(symbols.links(file).prepareClassQuery).apply {
                arguments[0] = ownerToken(target.type)
                arguments[1] = enumValue(symbol.owner.parameters[1].type, requireNotNull(target.query))
                arguments[2] = irInt(lookup)
            }
            if (nested != null) +nested
            +result
        }
        val route = when (plan) {
            is Constant -> if (guarded === result) Resolution.Constant else Resolution.Direct
            UNINDEXED_MEMBERS -> decision.resolution
            DEPENDENCY_CONSTRUCT, DEPENDENCY_FACTORY -> Resolution.Indexed(mayFallback = false)
            else -> Resolution.Direct
        }
        return Replacement(guarded, decision.copy(resolution = route))
    }

    private fun IrBuilderWithScope.lowerMembers(
        target: LiteralTarget, parent: IrDeclarationParent, call: IrCall, plan: Specialization,
        singleName: String?, single: IrCall?,
    ): IrExpression? {
        val type = target.type
        val query = requireNotNull(target.query)
        if (target.hidden.blocks(query, singleName)) return null
        if (query == ClassOperation.ANNOTATIONS) {
            accessors.reader(type, target.hidden.annotationAccessor)?.let { return irCall(it) }
        }
        val direct = members.lower(this, parent, type, call, query, singleName = singleName) ?: return null
        return if (plan == MEMBERS) direct else unindexedMembers(parent, type, query, direct, call, single)
    }

    // Keep the compiled literal only when there is no provider. Reuse the user's exact single predicate
    // on the live collection without evaluating the direct branch or reconstructing the selection.
    private fun IrBuilderWithScope.unindexedMembers(
        parent: IrDeclarationParent, type: IrClass, query: ClassOperation, direct: IrExpression, call: IrCall, single: IrCall?,
    ): IrExpression = irBlock(resultType = single?.type ?: call.type) {
        val members = irTemporary(irCall(symbols.links(parent).unindexedMembers).apply {
            arguments[0] = ownerToken(type)
            arguments[1] = enumValue(symbol.owner.parameters.last().type, query)
        })
        val collection = irAs(irGet(members), call.type)
        val live = single?.apply { arguments[0] = collection } ?: collection
        +irIfNull(live.type, irGet(members), direct, live)
    }

    // A linked provider sees added overloads and changed defaults even in a frozen consumer.
    // Plain Kotlin dependencies need the direct path because they may have no provider.
    private fun IrBuilderWithScope.dependencyChoice(
        file: IrFile, owner: IrClass, direct: IrExpression, result: IrType = direct.type, indexed: (IrVariable) -> IrExpression,
    ): IrExpression = irBlock(resultType = result) {
        val token = irTemporary(IrClassReferenceImpl(startOffset, endOffset,
            context.irBuiltIns.kClassClass.starProjectedType, owner.symbol, owner.symbol.starProjectedType))
        val entry = irCall(symbols.links(file).constructorOwner).apply { arguments[0] = irGet(token) }
        +irIfNull(result, entry, direct, indexed(token))
    }
}
