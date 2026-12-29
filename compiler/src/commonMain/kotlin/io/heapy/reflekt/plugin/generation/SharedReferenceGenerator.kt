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

internal class SharedReferenceGenerator(
    private val plugin: IrPluginContext, private val symbols: CompilerSymbols, private val signatures: SharedReferences,
) {
    private val types = plugin.irBuiltIns

    fun emit(
        builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrFunction, property: IrProperty?,
    ): IrExpression? = with(builder) {
        val owner = target.parent as? IrClass ?: return null
        val signature = signatures.signature(target, owner, property) ?: return null
        val body = if (property == null) irInt(target.parameters.size) else {
            val fn = wrapper(plugin, parent, target, symbols)
            val type = types.functionN(fn.parameters.size).typeWith(fn.parameters.map { it.type } + fn.returnType)
            IrFunctionExpressionImpl(startOffset, endOffset, type, fn, IrStatementOrigin.LAMBDA)
        }
        val links = symbols.links(parent)
        irCall(if (property == null) links.sharedFunction else links.sharedProperty).apply {
            arguments[0] = IrClassReferenceImpl(startOffset, endOffset, types.kClassClass.starProjectedType,
                owner.symbol, owner.symbol.starProjectedType)
            arguments[1] = irString((property ?: target).name.asString())
            arguments[2] = irString(signature)
            arguments[3] = body
        }
    }
}
