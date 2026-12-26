package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid

/** Only a body in its original lexical scope can resolve this@Outer or a foreign declaration's defaults. */
internal sealed interface DefaultArguments {
    data object Local : DefaultArguments
    data class KotlinDispatch(val slots: List<Int>) : DefaultArguments
    data class Inherited(val declaration: IrSimpleFunction, val slots: List<Int>) : DefaultArguments
    data object Unavailable : DefaultArguments
}

internal fun IrFunction.analyzeDefaults(): DefaultArguments {
    val slots = parameters.indices.filter { parameters[it].hasDefaultValue() }
    if (slots.isEmpty()) return DefaultArguments.Local
    val inherited = (this as? IrSimpleFunction)?.defaultOwner()?.takeUnless { it == this }
    val capturesOuter = parentClassOrNull?.isInner == true && parameters.any { it.capturesOuterReceiver() }
    if (inherited == null && !capturesOuter) return DefaultArguments.Local
    // Each omitted argument requires a statically different IR call. Bound code size to eight leaves.
    if (slots.size <= 3) return DefaultArguments.KotlinDispatch(slots)
    if (inherited != null) return DefaultArguments.Inherited(inherited, slots)
    return DefaultArguments.Unavailable
}

private fun IrSimpleFunction.defaultOwner(): IrSimpleFunction? {
    if (!isFakeOverride && parameters.any { it.defaultValue != null }) return this
    return overriddenSymbols.firstNotNullOfOrNull { it.owner.defaultOwner() }
}

private fun IrValueParameter.capturesOuterReceiver(): Boolean {
    var captured = false
    defaultValue?.acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            if (!captured) element.acceptChildrenVoid(this)
        }
        override fun visitGetValue(expression: IrGetValue) {
            if (expression.symbol.owner.parent is IrClass) captured = true
        }
    })
    return captured
}
