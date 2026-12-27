package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.name.Name

/** JVM annotation text uses Java literal spelling for scalar values and array elements. */
internal class AnnotationLiterals(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    private val owner: IrClass,
) {
    private val builtins = plugin.irBuiltIns
    private val quote by lazy { quoteMethod() }

    fun render(builder: IrBuilderWithScope, value: IrExpression): IrExpression = with(builder) {
        val type = value.type
        when {
            type.isByte() -> format("(byte)0x%02x", value)
            type.isString() || type.isChar() -> irCall(quote).apply {
                arguments[0] = if (type.isString()) value else irConcat().apply { arguments += value }
                arguments[1] = irString(if (type.isString()) "\"" else "'")
            }
            type.isFloat() || type.isDouble() -> floating(value, if (type.isFloat()) "f" else "")
            else -> irConcat().apply {
                arguments += value
                if (type.isLong()) arguments += irString("L")
            }
        }
    }

    private fun IrBuilderWithScope.format(pattern: String, value: IrExpression) = irCall(symbols.stringFormat).apply {
        arguments[0] = irString(pattern)
        arguments[1] = irVararg(builtins.anyNType, listOf(irImplicitCast(value, builtins.anyNType)))
    }

    private fun IrBuilderWithScope.floating(value: IrExpression, suffix: String) =
        irBlock(resultType = builtins.stringType) {
            val text = irTemporary(irConcat().apply { arguments += value })
            val literal = irConcat().apply { arguments += irGet(text); arguments += irString(suffix) }
            val special = listOf("NaN" to "0.0", "Infinity" to "1.0", "-Infinity" to "-1.0")
            +special.fold(literal as IrExpression) { next, (name, numerator) ->
                irIfThenElse(builtins.stringType, irEquals(irGet(text), irString(name)),
                    irString("$numerator$suffix/0.0$suffix"), next)
            }
        }

    private fun IrBuilderWithScope.append(builder: IrVariable, value: IrExpression) =
        irCall(if (value.type.isChar()) symbols.appendChar else symbols.appendString).apply {
            arguments[0] = irGet(builder)
            arguments[1] = value
        }

    // One method per implementation, including when both String and Char arrays are present.
    private fun quoteMethod() = plugin.irFactory.buildFun {
        name = Name.identifier("reflektQuote")
        returnType = builtins.stringType
        visibility = DescriptorVisibilities.PRIVATE
    }.apply {
        parent = owner
        owner.declarations.add(this)
        val text = addValueParameter("text", builtins.stringType)
        val mark = addValueParameter("mark", builtins.stringType)
        body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
            val out = irTemporary(irCallConstructor(symbols.builderConstructor, emptyList()))
            +append(out, irGet(mark))
            val size = irCall(symbols.stringLength).apply { arguments[0] = irGet(text) }
            val index = irTemporary(irInt(0), isMutable = true)
            +irWhile().apply {
                condition = irNotEquals(irGet(index), size)
                body = irBlock {
                    val char = irTemporary(irCall(symbols.method(builtins.stringClass.owner, "get")).apply {
                        arguments[0] = irGet(text)
                        arguments[1] = irGet(index)
                    })
                    val code = irTemporary(irCall(symbols.method(builtins.charClass.owner, "toInt")).apply {
                        arguments[0] = irGet(char)
                    })
                    +escape(out, char, code)
                    +irSet(index, irCall(builtins.intPlusSymbol).apply {
                        arguments[0] = irGet(index)
                        arguments[1] = irInt(1)
                    })
                }
            }
            +append(out, irGet(mark))
            +irReturn(irCall(symbols.builderText).apply { arguments[0] = irGet(out) })
        }
    }

    private fun IrBuilderWithScope.escape(out: IrVariable, char: IrVariable, code: IrVariable): IrExpression {
        fun less(a: IrExpression, b: IrExpression) = irCall(builtins.lessFunByOperandType.getValue(builtins.intClass)).apply {
            arguments[0] = a
            arguments[1] = b
        }
        val invalid = irIfThenElse(builtins.booleanType, less(irGet(code), irInt(32)), irTrue(), less(irInt(126), irGet(code)))
        val ordinary = append(out, irGet(char))
        val unicode = append(out, format("\\u%04x", irGet(code)))
        val value = irIfThenElse(ordinary.type, invalid, unicode, ordinary)
        val escapes = "\b\u000c\n\r\t'\"\\"
        return escapes.indices.fold(value as IrExpression) { next, i ->
            val literal = irString("\\" + "bfnrt'\"\\"[i])
            irIfThenElse(ordinary.type, irEquals(irGet(code), irInt(escapes[i].code)), append(out, literal), next)
        }
    }
}
