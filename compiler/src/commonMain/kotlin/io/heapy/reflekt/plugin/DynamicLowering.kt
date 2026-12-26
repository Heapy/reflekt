package io.heapy.reflekt.plugin

import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.plugin.recognition.*
import io.heapy.reflekt.plugin.resolution.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal class DynamicLowering(private val plugin: IrPluginContext, private val symbols: CompilerSymbols) {
    private fun helper(name: String) = symbols.helper(name)

    private fun IrBuilderWithScope.invocationTarget(receiver: IrExpression): IrCall? {
        if (receiver !is IrCall) return null
        val target = when (receiver.symbol) {
            helper("indexedSingleMember") -> helper("indexedMemberTarget")
            helper("indexedSingleConstructor") -> helper("indexedConstructorTarget")
            else -> return null
        }
        return irCall(target).apply {
            receiver.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
        }
    }

    fun singleMember(call: IrCall, type: IrExpression, name: String?, lite: Boolean, scope: IrSymbol): IrExpression {
        val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
        val function = when {
            name == null -> "indexedSingleConstructor"
            lite -> "liteSingleMember"
            else -> "indexedSingleMember"
        }
        return builder.irCall(helper(function), call.type).apply {
            arguments[0] = type
            if (name != null) arguments[1] = builder.irString(name)
        }
    }

    fun lower(call: IrCall, scope: IrSymbol, decision: ResolvedCall): IrExpression {
        if (decision.resolution !is Resolution.Indexed || decision.operation.surface == Surface.DSL) return call
        val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
        return with(builder) {
            when (val rule = decision.operation.rule) {
                is Rule.ClassQuery -> if (decision.operation.surface == Surface.LITE) call else query(call, rule.operation)
                is Rule.Helper -> emitHelper(call, rule)
                is Rule.Callable -> callable(call, decision.operation.signature, rule)
                else -> call // The DSL and adapter methods already dispatch on a generated handle.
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
        val value = irCall(helper("indexedClassValue")).apply {
            arguments[0] = call.arguments[0]
            arguments[1] = enumValue(symbol.owner.parameters.last().type, operation)
        }
        return irAs(value, call.type)
    }

    private fun IrBuilderWithScope.emitHelper(call: IrCall, rule: Rule.Helper): IrExpression {
        val target = helper(rule.function)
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
        return if (narrow) irAs(value, call.type) else value
    }

    private fun IrBuilderWithScope.callable(call: IrCall, signature: Signature, rule: Rule.Callable): IrExpression {
        val receiver = requireNotNull(call.arguments[0])
        val lookup = helper(if (rule.functionOnly) "indexedFunction" else "indexedCallable")
        val base = requireNotNull(lookup.owner.returnType.classOrNull)
        val method = when (signature.form) {
            Form.FUNCTION -> base.owner.functions.single {
                it.name.asString() == signature.name && it.parameters.size == call.arguments.size
            }
            Form.GET -> requireNotNull(base.owner.properties.single { it.name.asString() == signature.name }.getter)
            Form.SET -> error("Unregistered callable setter ${signature.name}")
        }
        val immediate = if (signature.form == Form.FUNCTION) invocationTarget(receiver) else null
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
