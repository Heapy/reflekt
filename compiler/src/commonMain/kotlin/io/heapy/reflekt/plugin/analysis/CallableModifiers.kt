package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.*
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

internal fun IrFunction.modifierBits(property: IrProperty?, accessor: IrSimpleFunction? = null): Int {
    var bits = when (visibility) {
        DescriptorVisibilities.PUBLIC -> FUNCTION_PUBLIC
        DescriptorVisibilities.PROTECTED -> FUNCTION_PROTECTED
        DescriptorVisibilities.INTERNAL -> FUNCTION_INTERNAL
        DescriptorVisibilities.PRIVATE -> FUNCTION_PRIVATE
        else -> error("Unsupported callable visibility $visibility")
    }
    if (this is IrConstructor) {
        bits = bits or FUNCTION_CONSTRUCTOR or FUNCTION_FINAL
        if (isPrimary) bits = bits or FUNCTION_PRIMARY
    }
    if (this is IrSimpleFunction) bits = bits or methodBits(accessor ?: this)
    if (returnType.hasTypeMarkers()) bits = bits or FUNCTION_MARKED_RETURN
    if (property?.isLateinit == true) bits = bits or FUNCTION_LATEINIT
    if (property?.isConst == true) bits = bits or FUNCTION_CONST
    if (property != null) bits = bits or property.accessBits(this)
    if (parameters.any { it.kind == IrParameterKind.ExtensionReceiver }) bits = bits or FUNCTION_EXTENSION
    return bits
}

internal expect fun IrProperty.emitsAccessor(accessor: IrSimpleFunction): Boolean

// Use the same JVM decision for access flags and runtime annotation carriers.
internal fun IrAnnotationContainer.isOmittedAccessor(): Boolean {
    val method = when (this) {
        is IrSimpleFunction -> this
        is IrValueParameter -> parent as? IrSimpleFunction
        else -> null
    } ?: return false
    val property = method.correspondingPropertySymbol?.owner ?: return false
    return !property.emitsAccessor(method)
}

// For multifile functions the reference points at the part. Full invokes the forwarding facade,
// so the part's initialization is inside the target and its failures must stay wrapped.
internal val IrSimpleFunction.staticOwner: IrDeclarationParent?
    get() = if (dispatchReceiverParameter != null || implicitDispatchReceiver != null) null else when (val owner = parent) {
        is IrClass -> owner
        is IrFile -> owner.takeUnless { it.multifileFacade }
        else -> null
    }

private fun IrProperty.accessBits(function: IrFunction): Int {
    val writer = setter
    if (writer != null && function === writer) {
        return if (emitsAccessor(writer)) FUNCTION_SETTER or FUNCTION_SETTER_METHOD else FUNCTION_SETTER
    }
    var bits = if (backingField != null) FUNCTION_FIELD else 0
    if (getter?.let(::emitsAccessor) == true) bits = bits or FUNCTION_GETTER_METHOD
    if (writer != null && emitsAccessor(writer)) bits = bits or FUNCTION_SETTER_METHOD
    return bits
}

private fun IrSimpleFunction.methodBits(declaration: IrSimpleFunction): Int {
    // Full 2.5 reports Any's open modality even when a subinterface retains its own receiver.
    val any = if (lookupJvmMethodAnnotations && isFakeOverride) anyMethodDeclaration() else null
    var bits = when (any?.modality ?: declaration.modality) {
        Modality.OPEN -> FUNCTION_OPEN
        Modality.ABSTRACT -> FUNCTION_ABSTRACT
        Modality.FINAL -> FUNCTION_FINAL
        Modality.SEALED -> error("A function cannot be sealed")
    }
    if (declaration.modality == Modality.ABSTRACT && declaration.hasBinaryAnnotations())
        bits = bits or FUNCTION_METHOD_ANNOTATIONS
    if (staticOwner != null) bits = bits or FUNCTION_STATIC
    if (!isFakeOverride) bits = bits or FUNCTION_DECLARED
    if (isSuspend) bits = bits or FUNCTION_SUSPEND
    return bits or functionFlags()
}

internal fun IrSimpleFunction.functionFlags(): Int {
    var bits = 0
    if (isInline) bits = bits or FUNCTION_INLINE
    if (isOperator) bits = bits or FUNCTION_OPERATOR
    if (isInfix) bits = bits or FUNCTION_INFIX
    if (isExternal) bits = bits or FUNCTION_EXTERNAL
    return bits
}
