package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.java.JavaDescriptorVisibilities.PACKAGE_VISIBILITY

// Full checks the declaring JVM class. Only code generated into a known file can use package access.
internal fun IrClass.requiresJvmAccess(from: IrFile? = null): Boolean =
    visibility == DescriptorVisibilities.PRIVATE || visibility == PACKAGE_VISIBILITY &&
        (from == null || getPackageFragment().packageFqName != from.packageFqName)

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
    return hasLocalAnnotation(plugin, current) || returnType.hasLocalType(plugin, current) ||
        parameters.any { it.hasLocalAnnotation(plugin, current) || it.type.hasLocalType(plugin, current) } ||
        typeParameters.any { parameter -> parameter.superTypes.any { it.hasLocalType(plugin, current) } }
}

internal fun IrProperty.needsParentRow(plugin: IrPluginContext) = isFakeOverride && (
    hasLocalAnnotation(plugin, file) || getter?.needsParentRow(plugin) == true || setter?.needsParentRow(plugin) == true
)

private fun IrAnnotationContainer.hasLocalAnnotation(plugin: IrPluginContext, from: IrFile): Boolean {
    if (requiresOwner(plugin, from)) return true
    // Full can take parameter annotations from the physical JVM implementation, even
    // when an interface supplies the logical override. Track both sets before filtering.
    val physical = annotationDeclaration()
    return physical !== this && physical.requiresOwner(plugin, from)
}

private fun IrAnnotationContainer.requiresOwner(plugin: IrPluginContext, from: IrFile) = annotations.any { annotation ->
    val type = annotation.classSymbol.owner
    // Neither the marker nor its class literals need appear in the child source.
    val record: (IrClass) -> Unit = { plugin.recordLookup(it, from) }
    val local = type.hasPrivateOwner(record = record)
    type.isRuntimeAnnotation() && (local || annotation.containsPrivateType(record))
}

private fun IrType.hasLocalType(plugin: IrPluginContext, from: IrFile): Boolean = this is IrSimpleType &&
    (classOrNull?.owner?.hasPrivateOwner(from) { plugin.recordLookup(it, from) } == true ||
        arguments.any { it.typeOrNull?.hasLocalType(plugin, from) == true })
