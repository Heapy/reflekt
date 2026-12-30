package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.name.Name

internal fun IrBuilderWithScope.lambda(
    plugin: IrPluginContext, parent: IrDeclarationParent, input: IrType, output: IrType,
    generate: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter) -> Unit,
): IrExpression {
    val builtins = plugin.irBuiltIns
    val fn = plugin.irFactory.buildFun {
        name = Name.special("<anonymous>")
        returnType = output
        visibility = DescriptorVisibilities.LOCAL
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply {
        this.parent = parent
        val parameter = addValueParameter("input", input)
        body = DeclarationIrBuilder(plugin, symbol).irBlockBody { generate(this@apply, parameter) }
    }
    return IrFunctionExpressionImpl(startOffset, endOffset, builtins.functionN(1).typeWith(input, output),
        fn, IrStatementOrigin.LAMBDA)
}

internal fun IrBuilderWithScope.supplier(
    plugin: IrPluginContext, enclosing: IrDeclarationParent, create: IrBuilderWithScope.() -> IrExpression,
): IrExpression = requireNotNull(typedSupplier(plugin, enclosing, plugin.irBuiltIns.anyType) { create() })

internal fun IrBuilderWithScope.typedSupplier(
    plugin: IrPluginContext, enclosing: IrDeclarationParent, output: IrType,
    create: IrBuilderWithScope.(IrSimpleFunction) -> IrExpression?,
): IrExpression? {
    val fn = plugin.irFactory.buildFun {
        name = Name.special("<anonymous>")
        returnType = output
        visibility = DescriptorVisibilities.LOCAL
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply { parent = enclosing }
    val builder = DeclarationIrBuilder(plugin, fn.symbol)
    val result = builder.create(fn) ?: return null
    fn.body = builder.irBlockBody { +irReturn(result) }
    return IrFunctionExpressionImpl(startOffset, endOffset, plugin.irBuiltIns.functionN(0).typeWith(output),
        fn, IrStatementOrigin.LAMBDA)
}
