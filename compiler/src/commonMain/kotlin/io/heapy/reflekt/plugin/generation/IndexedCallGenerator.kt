package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.symbols.enumValue
import io.heapy.reflekt.plugin.optimization.constructorLookupOrigin
import io.heapy.reflekt.plugin.optimization.invocationTarget
import io.heapy.reflekt.plugin.optimization.memberLookupOrigin

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.recognition.*
import io.heapy.reflekt.plugin.resolution.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal fun IrBuilderWithScope.indexedClassValue(
    symbols: CompilerSymbols, receiver: IrExpression, operation: ClassOperation, result: IrType,
): IrExpression {
    val value = irCall(symbols.helper("indexedClassValue")).apply {
        arguments[0] = receiver
        arguments[1] = enumValue(symbol.owner.parameters.last().type, operation)
    }
    return irAs(value, result)
}

internal class IndexedCallGenerator(
    private val plugin: IrPluginContext, private val symbols: CompilerSymbols, private val directInvocation: Boolean,
) {
    private fun helper(name: String) = symbols.helper(name)

    fun singleMember(call: IrCall, type: IrExpression, name: String?, lite: Boolean, scope: IrSymbol): IrExpression {
        val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
        val function = when {
            name == null -> "indexedSingleConstructor"
            lite -> "liteSingleMember"
            else -> "indexedSingleMember"
        }
        return builder.irCall(helper(function), call.type).apply {
            if (!lite) origin = if (name == null) constructorLookupOrigin else memberLookupOrigin
            arguments[0] = type
            if (name != null) arguments[1] = builder.irString(name)
        }
    }

    fun lower(call: IrCall, file: IrFile, scope: IrSymbol, decision: ResolvedCall): IrExpression {
        if (!decision.needsBridge) return call
        val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
        return with(builder) {
            when (val rule = decision.operation.rule) {
                is Rule.ClassQuery -> query(call, rule.operation)
                is Rule.Helper -> emitHelper(call, file, rule)
                is Rule.Callable -> callable(call, decision.operation.signature, rule)
                else -> error("No bridge for $rule")
            }
        }
    }

    private fun IrBuilderWithScope.query(call: IrCall, operation: ClassOperation): IrExpression {
        if (operation.modifier != 0) {
            return irCall(helper("indexedClassFlag")).apply {
                arguments[0] = call.arguments[0]
                arguments[1] = irInt(operation.modifier)
            }
        }
        return indexedClassValue(symbols, requireNotNull(call.arguments[0]), operation, call.type)
    }

    private fun IrBuilderWithScope.emitHelper(call: IrCall, file: IrFile, rule: Rule.Helper): IrExpression {
        val target = symbols.links(file).adapter(call.symbol.owner, rule)
        val builtins = plugin.irBuiltIns
        val narrow = rule.arguments == TypeArguments.NARROW_RESULT || rule.arguments == TypeArguments.ERASED_CAST
        val value = irCall(target, if (narrow) target.owner.returnType else call.type).apply {
            when (rule.arguments) {
                TypeArguments.COPY -> call.typeArguments.forEachIndexed { index, arg -> typeArguments[index] = arg }
                TypeArguments.RECEIVER -> {
                    val receiver = call.arguments[0]!!.type as IrSimpleType
                    receiver.arguments.forEachIndexed { i, arg -> typeArguments[i] = arg.typeOrNull ?: builtins.anyNType }
                }
                TypeArguments.ERASED_CAST -> {
                    typeArguments[0] = builtins.anyType
                    type = builtins.anyType
                }
                TypeArguments.NARROW_RESULT -> Unit
            }
            call.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
        }
        // The helper has already checked KClass.isInstance. A second Kotlin 'as' would
        // reject read-only collections that satisfy the erased JVM class, unlike Full.
        return if (narrow) irImplicitCast(value, call.type) else value
    }

    private fun IrBuilderWithScope.callable(call: IrCall, signature: Signature, rule: Rule.Callable): IrExpression {
        val receiver = requireNotNull(call.arguments[0])
        val lookup = helper(if (rule.functionOnly) "indexedFunction" else "indexedCallable")
        val base = requireNotNull(lookup.owner.returnType.classOrNull)
        val method = symbols.callable(base.owner, signature)
        val immediate = if (directInvocation && signature.form == Form.FUNCTION && receiver is IrCall)
            invocationTarget(receiver, symbols)?.let { target ->
                irCall(target).apply { receiver.arguments.forEachIndexed { index, arg -> arguments[index] = arg } }
            } else null
        val resolved = immediate ?: irCall(lookup, base.starProjectedType).apply {
            typeArguments[0] = plugin.irBuiltIns.anyNType
            arguments[0] = receiver
        }
        return irCall(method.symbol, call.type).apply {
            arguments[0] = resolved
            for (i in 1 until call.arguments.size) arguments[i] = call.arguments[i]
        }
    }
}
