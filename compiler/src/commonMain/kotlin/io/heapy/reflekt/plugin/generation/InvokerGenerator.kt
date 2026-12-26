package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.adapterCall
import io.heapy.reflekt.plugin.analysis.DefaultArguments
import io.heapy.reflekt.plugin.callable
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrVarargImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid

internal class InvokerGenerator(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    private val inputs: IrType,
) {
    private val builtins = plugin.irBuiltIns
    private val value = builtins.arrayClass.owner.functions.single { it.name.asString() == "get" }
    private val omitted = symbols.helper("isArgumentOmitted")

    fun generate(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrFunction, defaults: DefaultArguments) =
        builder.lambda(plugin, parent, inputs, builtins.anyNType, target.isSuspend) { wrapper, args ->
            when (defaults) {
                DefaultArguments.Local -> localCall(target, wrapper, args)
                is DefaultArguments.KotlinDispatch -> +irReturn(kotlinCall(target, args, defaults.slots))
                is DefaultArguments.Inherited -> {
                    val missing = defaults.slots.map { missing(args, it) }.reduce { left, right ->
                        irIfThenElse(builtins.booleanType, left, irTrue(), right)
                    }
                    val inherited = symbols.helper(if (target.isSuspend) "callInheritedSuspend" else "callInherited")
                    val bridge = irCall(inherited).apply {
                        arguments[0] = callable(plugin, wrapper, defaults.declaration)
                        arguments[1] = irGet(args)
                    }
                    +irReturn(irIfThenElse(builtins.anyNType, missing, bridge, kotlinCall(target, args, emptyList())))
                }
                DefaultArguments.Unavailable -> error("Cannot emit an unavailable default")
            }
        }

    private fun IrBuilderWithScope.missing(args: IrValueParameter, slot: Int): IrExpression = irCall(omitted).apply {
        arguments[0] = irGet(args)
        arguments[1] = irInt(slot)
    }

    /** Leave absent arguments empty so Kotlin generates its own default dispatch in declaration order. */
    private fun IrBuilderWithScope.kotlinCall(
        target: IrFunction, args: IrValueParameter, slots: List<Int>, depth: Int = 0, mask: Int = 0,
    ): IrExpression {
        if (depth < slots.size) return irIfThenElse(
            target.returnType.eraseTypeParameters(), missing(args, slots[depth]),
            kotlinCall(target, args, slots, depth + 1, mask or (1 shl depth)),
            kotlinCall(target, args, slots, depth + 1, mask),
        )
        return adapterCall(target).apply {
            for ((i, parameter) in target.parameters.withIndex()) {
                val slot = slots.indexOf(i)
                if (slot >= 0 && mask and (1 shl slot) != 0) continue
                val type = parameter.type.eraseTypeParameters()
                val supplied = irAs(irCall(value.symbol, builtins.anyNType).apply {
                    arguments[0] = irGet(args)
                    arguments[1] = irInt(i)
                }, type)
                val element = parameter.varargElementType
                arguments[i] = if (element == null || slot >= 0) supplied else irIfThenElse(
                    type, missing(args, i), IrVarargImpl(startOffset, endOffset, type, element.eraseTypeParameters(), emptyList()), supplied,
                )
            }
        }
    }

    private fun IrBlockBodyBuilder.localCall(target: IrFunction, wrapper: IrSimpleFunction, args: IrValueParameter) {
        val locals = mutableMapOf<IrValueDeclaration, IrVariable>()
        for ((i, p) in target.parameters.withIndex()) {
            fun read(fn: IrSimpleFunctionSymbol, type: IrType) = irCall(fn, type).apply {
                arguments[0] = irGet(args)
                arguments[1] = irInt(i)
            }
            val erased = p.type.eraseTypeParameters()
            val supplied = irAs(read(value.symbol, builtins.anyNType), erased)
            // Default expressions may read the receiver and earlier arguments. Evaluate them once, in order.
            val default = p.defaultValue?.expression?.deepCopyWithSymbols(wrapper)?.transform(
                object : IrElementTransformerVoid() {
                    override fun visitGetValue(expression: IrGetValue): IrExpression =
                        locals[expression.symbol.owner]?.let { irGet(it) } ?: expression
                }, null
            ) ?: p.varargElementType?.let { IrVarargImpl(startOffset, endOffset, erased, it.eraseTypeParameters(), emptyList()) }
            if (target.typeParameters.isNotEmpty() || target.parentClassOrNull?.typeParameters?.isNotEmpty() == true) {
                default?.remapTypes(object : AbstractTypeRemapper() {
                    override fun remapTypeOrNull(type: IrType) = type.eraseTypeParameters()
                })
            }
            val argument = if (default == null) supplied
                else irIfThenElse(erased, read(omitted, builtins.booleanType), default, supplied)
            locals[p] = irTemporary(argument)
        }
        +irReturn(adapterCall(target).apply {
            target.parameters.forEachIndexed { index, p -> arguments[index] = irGet(locals.getValue(p)) }
        })
    }
}
