package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol

/** Only fuse compiler-generated lookups passed straight to call or callBy. */
internal fun invocationTarget(receiver: IrCall, symbols: CompilerSymbols): IrSimpleFunctionSymbol? =
    when (receiver.symbol) {
        symbols.helper("indexedSingleMember") -> symbols.helper("indexedMemberTarget")
        symbols.helper("indexedSingleConstructor") -> symbols.helper("indexedConstructorTarget")
        else -> null
    }
