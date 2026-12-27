package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.MemberKind
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

internal data class CallableSelection(val declarations: List<IrDeclaration>, val single: Boolean)

/** A partial list is never a successful specialization. */
internal fun analyzeCallables(owner: IrClass, operation: ClassOperation, singleName: String?): CallableSelection? {
    if (owner.typeParameters.isNotEmpty() || owner.isInner || owner.isValue ||
        owner.kind != ClassKind.CLASS || owner.visibility != PUBLIC) return null
    if (operation == ClassOperation.PRIMARY_CONSTRUCTOR || operation == ClassOperation.CONSTRUCTORS)
        return owner.constructorsFor(operation, singleName != null)
    val kind = operation.selection ?: return null
    val values = mutableListOf<IrDeclaration>()
    if (kind.properties && !values.addProperties(owner, operation, singleName)) return null
    if (kind.functions && !values.addFunctions(owner, operation, singleName)) return null
    if (singleName != null && values.size != 1) return null
    return CallableSelection(values, singleName != null)
}

private fun IrClass.constructorsFor(operation: ClassOperation, single: Boolean): CallableSelection? {
    if (modality == Modality.ABSTRACT || modality == Modality.SEALED) return null
    if (operation == ClassOperation.PRIMARY_CONSTRUCTOR) {
        val primary = primaryConstructor ?: return null
        return if (primary.visibility == PUBLIC) CallableSelection(listOf(primary), single = true) else null
    }
    val all = constructors.toList()
    if (all.any { it.visibility != PUBLIC } || (single && all.size != 1)) return null
    return CallableSelection(all, single)
}

private fun ClassOperation.accepts(fn: IrSimpleFunction): Boolean =
    extensions == null || extensions == fn.parameters.any { it.kind == IrParameterKind.ExtensionReceiver }

private fun ClassOperation.excludes(declaration: IrOverridableDeclaration<*>, name: String?): Boolean =
    (declaredOnly && declaration.isFakeOverride) || (name != null && declaration.name.asString() != name)

private fun MutableList<IrDeclaration>.addProperties(
    owner: IrClass, operation: ClassOperation, name: String?,
): Boolean {
    for (property in owner.declarations.filterIsInstance<IrProperty>()) {
        if (operation.excludes(property, name)) continue
        val getter = property.getter ?: return false
        if (getter.hasContextSlots()) {
            if (operation.extensions != null) continue
            return false
        }
        if (!operation.accepts(getter)) continue
        if (getter.visibility != PUBLIC || property.isDelegated || property.isVar && property.setter?.visibility != PUBLIC)
            return false
        if (!getter.hasPropertyShape()) return false
        add(property)
    }
    return true
}

private fun MutableList<IrDeclaration>.addFunctions(
    owner: IrClass, operation: ClassOperation, name: String?,
): Boolean {
    for (fn in owner.declarations.filterIsInstance<IrSimpleFunction>()) {
        if (fn.correspondingPropertySymbol != null || operation.excludes(fn, name)) continue
        if (fn.dispatchReceiverParameter == null || !operation.accepts(fn)) continue
        if (fn.visibility != PUBLIC || fn.typeParameters.isNotEmpty() || fn.isSuspend) return false
        add(fn)
    }
    return true
}

/** A category bit covers every member of that kind, including extension and private declarations. */
internal fun IrClass.coversMembers(kind: MemberKind): Boolean {
    if (!supportsCallableIndex() || typeParameters.isNotEmpty()) return false
    return declarations.all { entry ->
        when (entry) {
            is IrProperty -> !kind.properties || entry.supportsPropertyIndex()
            is IrSimpleFunction -> !kind.functions || !entry.isInstanceMethod() ||
                entry.supportsMethodIndex()
            else -> true
        }
    }
}
