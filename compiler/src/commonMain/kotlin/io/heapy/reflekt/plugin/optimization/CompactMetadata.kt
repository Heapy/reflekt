package io.heapy.reflekt.plugin.optimization

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*

/** Only elide facts that the shared runtime recipe reproduces exactly. */
internal fun IrClass.hasPlainClassFacts(plugin: IrPluginContext): Boolean =
    kind == ClassKind.CLASS && !isInner && !isValue && modality != Modality.SEALED &&
        annotations.isEmpty() && typeParameters.isEmpty() && declarations.none { it is IrClass } &&
        superTypes.singleOrNull() == plugin.irBuiltIns.anyType

internal fun IrFunction.hasStandardAnyParameters(): Boolean {
    if (parameters.any { it.annotations.isNotEmpty() || it.defaultValue != null || it.varargElementType != null })
        return false
    return if (name.asString() == "equals") parameters.size == 2 && parameters.last().name.asString() == "other"
    else parameters.size == 1
}

internal fun IrFunction.hasPlainSignature(property: IrProperty?): Boolean =
    typeParameters.isEmpty() && parameters.size <= 2 && annotations.isEmpty() &&
        parameters.all { it.annotations.isEmpty() } && property?.isDelegated != true &&
        property?.annotations.isNullOrEmpty() && (this !is IrSimpleFunction || (!isSuspend && !isFakeOverride))
