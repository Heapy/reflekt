package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.FunctionModifiers as Flag
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

internal fun IrFunction.modifierBits(property: IrProperty?): Int {
    var bits = when (visibility) {
        DescriptorVisibilities.PUBLIC -> Flag.PUBLIC
        DescriptorVisibilities.PROTECTED -> Flag.PROTECTED
        DescriptorVisibilities.INTERNAL -> Flag.INTERNAL
        DescriptorVisibilities.PRIVATE -> Flag.PRIVATE
        else -> error("Unsupported callable visibility $visibility")
    }
    if (this is IrConstructor) {
        bits = bits or Flag.CONSTRUCTOR or Flag.FINAL
        if (isPrimary) bits = bits or Flag.PRIMARY
    }
    if (this is IrSimpleFunction) bits = bits or methodBits()
    if (isInline) bits = bits or Flag.INLINE
    if (property?.isLateinit == true) bits = bits or Flag.LATEINIT
    if (property?.isConst == true) bits = bits or Flag.CONST
    if (property != null) bits = bits or if (property.setter == this) Flag.SETTER else property.accessBits()
    if (parameters.any { it.kind == IrParameterKind.ExtensionReceiver }) bits = bits or Flag.EXTENSION
    return bits
}

internal expect fun IrProperty.emitsAccessor(accessor: IrSimpleFunction): Boolean

private fun IrProperty.accessBits(): Int {
    var bits = if (backingField != null) Flag.FIELD else 0
    if (getter?.let(::emitsAccessor) == true) bits = bits or Flag.GETTER_METHOD
    if (setter?.let(::emitsAccessor) == true) bits = bits or Flag.SETTER_METHOD
    return bits
}

private fun IrSimpleFunction.methodBits(): Int {
    var bits = when (modality) {
        Modality.OPEN -> Flag.OPEN
        Modality.ABSTRACT -> Flag.ABSTRACT
        Modality.FINAL -> Flag.FINAL
        Modality.SEALED -> error("A function cannot be sealed")
    }
    if (parent is IrClass && dispatchReceiverParameter == null) bits = bits or Flag.STATIC
    if (!isFakeOverride) bits = bits or Flag.DECLARED
    if (isOperator) bits = bits or Flag.OPERATOR
    if (isInfix) bits = bits or Flag.INFIX
    if (isExternal) bits = bits or Flag.EXTERNAL
    if (isSuspend) bits = bits or Flag.SUSPEND
    return bits
}
