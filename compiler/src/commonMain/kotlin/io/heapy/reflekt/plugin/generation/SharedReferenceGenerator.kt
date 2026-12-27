package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.optimization.SharedReferences
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal class SharedReferenceGenerator(private val plugin: IrPluginContext, private val symbols: CompilerSymbols) {
    private val types = plugin.irBuiltIns
    private val signatures = SharedReferences(plugin)

    fun emit(
        builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrFunction, property: IrProperty?,
    ): IrExpression? = with(builder) {
        val owner = target.parent as? IrClass ?: return null
        val signature = signatures.signature(target, owner, property) ?: return null
        val fn = wrapper(plugin, parent, target, symbols = symbols)
        val type = types.functionN(fn.parameters.size).typeWith(fn.parameters.map { it.type } + fn.returnType)
        irCall(symbols.helper(if (property == null) "sharedFunction" else "sharedProperty")).apply {
            arguments[0] = IrClassReferenceImpl(startOffset, endOffset, types.kClassClass.starProjectedType,
                owner.symbol, owner.symbol.starProjectedType)
            arguments[1] = irString((property ?: target).name.asString())
            arguments[2] = irString(signature)
            arguments[3] = IrFunctionExpressionImpl(startOffset, endOffset, type, fn, IrStatementOrigin.LAMBDA)
        }
    }
}
