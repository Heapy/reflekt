package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.plugin.CompilerSymbols
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.expressions.*

/** Only fuse compiler-generated lookups passed straight to call or callBy. */
internal fun IrBuilderWithScope.invocationTarget(receiver: IrExpression, symbols: CompilerSymbols): IrCall? {
    if (receiver !is IrCall) return null
    val target = when (receiver.symbol) {
        symbols.helper("indexedSingleMember") -> symbols.helper("indexedMemberTarget")
        symbols.helper("indexedSingleConstructor") -> symbols.helper("indexedConstructorTarget")
        else -> return null
    }
    return irCall(target).apply {
        receiver.arguments.forEachIndexed { index, arg -> arguments[index] = arg }
    }
}
