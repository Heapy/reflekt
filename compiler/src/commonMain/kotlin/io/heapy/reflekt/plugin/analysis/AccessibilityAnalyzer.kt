package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal fun canGenerateInvoker(target: IrFunction) =
    target.visibility in setOf(DescriptorVisibilities.PUBLIC, DescriptorVisibilities.INTERNAL,
        DescriptorVisibilities.PROTECTED, DescriptorVisibilities.PRIVATE) &&
        (target.visibility == DescriptorVisibilities.PUBLIC || !target.isFakeOverride)

// The backend cannot add synthetic accessors to java.lang.Enum.
internal fun IrFunction.isInheritedEnumMethod(): Boolean =
    isFakeOverride && parentClassOrNull?.kind == ClassKind.ENUM_CLASS && parameters.size == 1 &&
        (name.asString() == "clone" || name.asString() == "finalize")

internal fun IrClass.supportsCallableIndex(): Boolean {
    if (kind !in setOf(ClassKind.CLASS, ClassKind.OBJECT, ClassKind.INTERFACE, ClassKind.ENUM_CLASS)) return false
    if (!isInner) return true
    val owner = parentClassOrNull ?: return false
    return typeParameters.isEmpty() && owner.typeParameters.isEmpty() && !owner.isInner
}

internal fun IrProperty.supportsAccessors(getter: IrSimpleFunction): Boolean {
    if (!canGenerateInvoker(getter) || !getter.hasPropertyShape()) return false
    if (isDelegated && (backingField == null || getter.parameters.size != 1)) return false
    val checkedHandle = getter.parameters.size == 1 || getter.hasContextSlots()
    if (getter.visibility != DescriptorVisibilities.PUBLIC && !checkedHandle) return false
    if (!isVar) return true
    val setter = setter ?: return false
    return canGenerateInvoker(setter) && (checkedHandle || setter.visibility == DescriptorVisibilities.PUBLIC)
}

internal fun IrSimpleFunction.isInstanceMethod(): Boolean =
    correspondingPropertySymbol == null && (dispatchReceiverParameter != null || implicitDispatchReceiver != null)

internal fun IrSimpleFunction.supportsMethodIndex(): Boolean =
    (canGenerateInvoker(this) || isInheritedEnumMethod()) && typeParameters.none { it.isReified }

internal fun IrProperty.supportsPropertyIndex(): Boolean {
    val read = getter ?: return false
    return read.dispatchReceiverParameter == null || supportsAccessors(read)
}

// A fake override is registered in the child's file. A private annotation, class literal or
// package-local JVM slot must stay in the declaring provider and bind through the parent table.
internal fun IrFunction.needsParentRow(plugin: IrPluginContext): Boolean {
    if (!isFakeOverride) return false
    val current = file
    return hasLocalAnnotation(plugin, current) || returnType.hasLocalType(current) ||
        parameters.any { it.hasLocalAnnotation(plugin, current) || it.type.hasLocalType(current) } ||
        typeParameters.any { parameter -> parameter.superTypes.any { it.hasLocalType(current) } }
}

internal fun IrProperty.needsParentRow(plugin: IrPluginContext) = isFakeOverride && (
    hasLocalAnnotation(plugin, file) || getter?.needsParentRow(plugin) == true || setter?.needsParentRow(plugin) == true
)

private fun IrAnnotationContainer.hasLocalAnnotation(plugin: IrPluginContext, from: IrFile) = annotations.any {
    val type = it.classSymbol.owner
    // A fake override copies the parent's annotations. Its source file may never mention the marker.
    plugin.recordLookup(type, from)
    type.isRuntimeAnnotation() && (type.hasPrivateOwner() || it.containsPrivateType())
}

private fun IrType.hasLocalType(from: IrFile): Boolean = this is IrSimpleType &&
    (classOrNull?.owner?.hasPrivateOwner(from) == true || arguments.any { it.typeOrNull?.hasLocalType(from) == true })
