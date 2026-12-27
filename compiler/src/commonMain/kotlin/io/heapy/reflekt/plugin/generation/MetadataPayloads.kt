package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrSpreadElementImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrVarargImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.patchDeclarationParents
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.name.Name

/** Bound literal arrays and generated type projections before the JVM materializes them as bytecode. */
internal fun IrBuilderWithScope.boundedPayload(
    plugin: IrPluginContext, enclosing: IrDeclarationParent, value: IrExpression,
): IrExpression {
    if (value.payloadSize() <= REGISTRATION_LIMIT) return value
    return value.transform(object : IrElementTransformerVoid() {
        private var index = 0

        private fun part(slice: IrExpression) = irBlock(resultType = slice.type) {
            val helper = plugin.irFactory.buildFun {
                name = Name.identifier("payloadPart${index++}")
                returnType = slice.type
                visibility = DescriptorVisibilities.LOCAL
                origin = IrDeclarationOrigin.LOCAL_FUNCTION
            }.apply { parent = enclosing }
            helper.body = DeclarationIrBuilder(plugin, helper.symbol).irBlockBody {
                +irReturn(slice.patchDeclarationParents(helper))
            }
            +helper
            +irCall(helper)
        }

        // Explicit arguments are evaluated once, before reading any omitted defaults.
        // Extract their initializers in place, keeping the order and local references intact.
        override fun visitContainerExpression(expression: IrContainerExpression): IrExpression {
            super.visitContainerExpression(expression)
            if (expression.payloadSize() > REGISTRATION_LIMIT) {
                for (statement in expression.statements) {
                    if (statement !is IrVariable) continue
                    val value = statement.initializer ?: continue
                    if (value.payloadSize() > 1) statement.initializer = part(value)
                }
            }
            return expression
        }

        // Several annotation arguments can overflow together even if no individual array needs splitting.
        override fun visitFunctionAccess(expression: IrFunctionAccessExpression): IrExpression {
            super.visitFunctionAccess(expression)
            if (expression.payloadSize() > REGISTRATION_LIMIT) {
                for (i in expression.arguments.indices) {
                    val argument = expression.arguments[i] ?: continue
                    if (argument.payloadSize() > 1) expression.arguments[i] = part(argument)
                }
            }
            return expression
        }

        override fun visitVararg(expression: IrVararg): IrExpression {
            super.visitVararg(expression)
            val values = expression.elements
            val first = values.batchEnd(0) { it.payloadSize() }
            if (first == values.size) return expression
            fun array(elements: List<IrVarargElement>) =
                IrVarargImpl(startOffset, endOffset, expression.type, expression.varargElementType, elements)
            val parts = mutableListOf<IrVarargElement>()
            var start = 0
            while (start < values.size) {
                val end = if (start == 0) first else values.batchEnd(start) { it.payloadSize() }
                parts += IrSpreadElementImpl(startOffset, endOffset, part(array(values.subList(start, end))))
                start = end
            }
            return array(parts)
        }
    }, null)
}

internal fun IrBuilderWithScope.literalList(
    plugin: IrPluginContext, symbols: CompilerSymbols,
    element: IrType, values: List<IrExpression>, optional: Boolean = false, parent: IrDeclarationParent? = null,
): IrExpression {
    val type = plugin.irBuiltIns.listClass.typeWith(element)
    // Arrays.asList exposes the backing array's exception. Keep platform list bounds checks
    // and allocate the final backing storage once, including for large annotation payloads.
    if (values.size > 1 && !optional) return irBlock(resultType = type) {
        val result = irTemporary(irCallConstructor(symbols.sizedList, listOf(element)).apply {
            this.type = symbols.arrayList.symbol.typeWith(element)
            arguments[0] = irInt(values.size)
        })
        fun IrStatementsBuilder<*>.append(list: IrValueDeclaration, value: IrExpression) {
            +irCall(symbols.appendList).apply {
                arguments[0] = irGet(list)
                arguments[1] = value
            }
        }
        fun end(start: Int) = values.batchEnd(start) { it.payloadSize() }
        if (parent == null || end(0) == values.size) {
            for (value in values) append(result, value)
        } else {
            batchHelpers(plugin, parent, result, "annotations", values.size, ::end) { part, sink, start, end ->
                for (i in start until end) append(sink, values[i].patchDeclarationParents(part))
            }
        }
        +irGet(result)
    }
    return irCall(symbols.listFactory(values.size, optional), type).apply {
        typeArguments[0] = element
        if (values.isNotEmpty()) {
            val payload = values.singleOrNull() ?: irVararg(element.makeNullable(), values)
            arguments[0] = if (parent == null) payload else boundedPayload(plugin, parent, payload)
        }
    }
}
