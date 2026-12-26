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
    plugin: IrPluginContext, parent: IrSimpleFunction, input: IrType, output: IrType, suspending: Boolean = false,
    generate: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter) -> Unit,
): IrExpression {
    val builtins = plugin.irBuiltIns
    val fn = plugin.irFactory.buildFun {
        name = Name.special("<anonymous>")
        isSuspend = suspending
        returnType = output
        visibility = DescriptorVisibilities.LOCAL
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply {
        this.parent = parent
        val parameter = addValueParameter("input", input)
        body = DeclarationIrBuilder(plugin, symbol).irBlockBody { generate(this@apply, parameter) }
    }
    return IrFunctionExpressionImpl(startOffset, endOffset, (if (suspending) builtins.suspendFunctionN(1) else builtins.functionN(1)).typeWith(input, output),
        fn, IrStatementOrigin.LAMBDA)
}

internal fun IrBuilderWithScope.supplier(
    plugin: IrPluginContext, enclosing: IrDeclarationParent, create: IrBuilderWithScope.() -> IrExpression,
): IrExpression {
    val builtins = plugin.irBuiltIns
    val fn = plugin.irFactory.buildFun {
        name = Name.special("<anonymous>")
        returnType = builtins.anyType
        visibility = DescriptorVisibilities.LOCAL
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply {
        parent = enclosing
        body = DeclarationIrBuilder(plugin, symbol).irBlockBody { +irReturn(create()) }
    }
    return IrFunctionExpressionImpl(startOffset, endOffset, builtins.functionN(0).typeWith(builtins.anyType),
        fn, IrStatementOrigin.LAMBDA)
}
