package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.plugin.symbols.RuntimeFunctions
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrStatementOriginImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol

internal val memberLookupOrigin = IrStatementOriginImpl("REFLEKT_SINGLE_MEMBER")
internal val constructorLookupOrigin = IrStatementOriginImpl("REFLEKT_SINGLE_CONSTRUCTOR")

/** Only fuse compiler-generated lookups passed straight to call or callBy. */
internal fun invocationTarget(receiver: IrCall, links: RuntimeFunctions): IrSimpleFunctionSymbol? =
    when (receiver.origin) {
        memberLookupOrigin -> links.memberTarget
        constructorLookupOrigin -> links.constructorTarget
        else -> null
    }
