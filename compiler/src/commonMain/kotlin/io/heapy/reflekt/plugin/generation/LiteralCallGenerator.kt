package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.IncrementalLookups
import io.heapy.reflekt.plugin.analysis.LiteralTarget
import io.heapy.reflekt.plugin.analysis.ancestry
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
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal data class Replacement(val expression: IrExpression, val decision: ResolvedCall)

/** A failed emission leaves the original tree untouched and keeps its resolved route. */
internal class LiteralCallGenerator(
    private val context: IrPluginContext, symbols: CompilerSymbols, private val lookups: IncrementalLookups,
) {
    private val members = MemberGenerator(context, symbols)
    private val failure by lazy { symbols.helper("invocationFailure") }

    fun generate(
        call: IrCall, decision: ResolvedCall, target: LiteralTarget, plan: Specialization,
        file: IrFile, scope: IrSymbol, parent: IrDeclarationParent, singleName: String? = null,
    ): Replacement? {
        val builder = DeclarationIrBuilder(context, scope, call.startOffset, call.endOffset)
        val type = target.type
        val symbol = type.symbol
        // Removing the member that prevented specialization must invalidate this call too.
        lookups.record(type, file, target.needsMembers)
        val result = with(builder) {
            when (plan) {
                is Constant -> emitConstant(call, plan)
                MEMBERS -> {
                    val query = requireNotNull(target.query)
                    if (target.hidden.blocks(query, singleName)) return null
                    members.lower(this, parent, type, call, query, singleName = singleName)
                }
                LIVE_PARENTS -> {
                    this@LiteralCallGenerator.context.ancestry(type, file)
                    members.parents.live(this, parent, type, requireNotNull(target.query))
                }
                CONSTRUCT -> invocationBoundary(
                    parent, irCallConstructor(requireNotNull(target.constructor).symbol, emptyList()), failure,
                )
                FACTORY -> callable(this@LiteralCallGenerator.context, parent, requireNotNull(target.constructor))
                CLASS_OF -> IrClassReferenceImpl(startOffset, endOffset, call.type, symbol, symbol.starProjectedType)
                IS_INSTANCE -> irIs(call.arguments[1]!!, symbol.starProjectedType)
                CAST -> members.cast(this, type, call)
                SAFE_CAST -> typeOperator(call.type, call.arguments[1]!!, IrTypeOperator.SAFE_CAST, symbol.starProjectedType)
                SINGLETON -> if (type.kind == ClassKind.OBJECT) irGetObjectValue(type.defaultType, symbol) else irNull(call.type)
            }
        } ?: return null
        val route = if (plan is Constant) Resolution.Constant else Resolution.Direct
        return Replacement(result, decision.copy(resolution = route))
    }
}
