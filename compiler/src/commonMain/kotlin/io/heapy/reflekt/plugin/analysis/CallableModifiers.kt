package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.FunctionModifiers as Flag
import io.heapy.reflekt.ParameterModifiers as Parameter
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
    if (property?.setter == this) bits = bits or Flag.SETTER
    if (parameters.any { it.kind == IrParameterKind.ExtensionReceiver }) bits = bits or Flag.EXTENSION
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

internal fun IrValueParameter.modifierBits(): Int {
    var bits = when (kind) {
        IrParameterKind.DispatchReceiver -> Parameter.INSTANCE
        IrParameterKind.ExtensionReceiver -> Parameter.EXTENSION
        IrParameterKind.Regular -> Parameter.VALUE
        IrParameterKind.Context -> error("Context parameters require a separate index capability")
    }
    if (hasDefaultValue()) bits = bits or Parameter.OPTIONAL
    if (varargElementType != null) bits = bits or Parameter.VARARG
    return bits
}
