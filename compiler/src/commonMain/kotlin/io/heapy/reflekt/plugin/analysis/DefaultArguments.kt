package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

/** Inherited defaults may live in a dependency with no source body available to copy. */
internal sealed interface DefaultArguments {
    data object Local : DefaultArguments
    data class KotlinDispatch(val declaration: IrSimpleFunction, val slots: List<Int>) : DefaultArguments
    data class Inherited(val declaration: IrSimpleFunction, val slots: List<Int>) : DefaultArguments
}

internal fun IrFunction.analyzeDefaults(): DefaultArguments {
    val slots = parameters.indices.filter { parameters[it].hasDefaultValue() }
    if (slots.isEmpty()) return DefaultArguments.Local
    val inherited = (this as? IrSimpleFunction)?.defaultOwner()?.takeUnless { it == this } ?: return DefaultArguments.Local
    // Each omitted argument requires a statically different IR call. Bound code size to eight leaves.
    // The projected JVM continuation is an extra regular slot. At a full mask word Kotlin would
    // request an additional mask absent from the real suspend default stub. Use its owner instead.
    val extraMask = isSuspend && parameters.count { it.kind == IrParameterKind.Regular } % Int.SIZE_BITS == 0
    if (slots.size <= 3 && !extraMask) return DefaultArguments.KotlinDispatch(inherited, slots)
    return DefaultArguments.Inherited(inherited, slots)
}

private fun IrSimpleFunction.defaultOwner(): IrSimpleFunction? {
    if (!isFakeOverride && parameters.any { it.defaultValue != null }) return this
    return overriddenSymbols.firstNotNullOfOrNull { it.owner.defaultOwner() }
}
