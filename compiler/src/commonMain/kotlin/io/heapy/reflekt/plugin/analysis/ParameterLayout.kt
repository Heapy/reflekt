package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.ParameterModifiers
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.hasDefaultValue

/** A missing mapping prevents both specialization and publication of a partial signature. */
internal enum class ParameterRole(val bits: Int, val named: Boolean = false) {
    INSTANCE(ParameterModifiers.INSTANCE),
    EXTENSION(ParameterModifiers.EXTENSION),
    VALUE(ParameterModifiers.VALUE, named = true),
}

internal val IrParameterKind.indexRole: ParameterRole?
    get() = when (this) {
        IrParameterKind.DispatchReceiver -> ParameterRole.INSTANCE
        IrParameterKind.ExtensionReceiver -> ParameterRole.EXTENSION
        IrParameterKind.Regular -> ParameterRole.VALUE
        IrParameterKind.Context -> null
    }

internal fun IrFunction.hasIndexedParameters(): Boolean = parameters.all { it.kind.indexRole != null }

internal fun IrSimpleFunction.hasPropertyShape(): Boolean =
    parameters.size <= 2 && hasIndexedParameters() && typeParameters.none { it.isReified }

internal val IrValueParameter.indexName: String?
    get() = if (requireNotNull(kind.indexRole).named && !name.isSpecial) name.asString() else null

internal fun IrValueParameter.modifierBits(): Int {
    var bits = requireNotNull(kind.indexRole).bits
    if (hasDefaultValue()) {
        bits = bits or ParameterModifiers.OPTIONAL
        if (defaultValue == null && (parent as? IrSimpleFunction)?.isFakeOverride == false) {
            bits = bits or ParameterModifiers.OVERRIDE_DEFAULT
        }
    }
    if (varargElementType != null) bits = bits or ParameterModifiers.VARARG
    return bits
}
