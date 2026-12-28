package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.ClassOperation
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

internal data class CallableSelection(val declarations: List<IrDeclaration>, val single: Boolean)

// Full exposes the fixed JVM invoke interfaces through Function22. Wider source references
// implement a separate vararg interface and must remain keys for indexed views.
internal fun IrFunction.exposedAsFunction(): Boolean =
    visibility == PUBLIC && reflectionParameters.size + (if (isSuspend) 1 else 0) <= 22

/** A partial list is never a successful specialization. */
internal fun analyzeCallables(owner: IrClass, operation: ClassOperation, singleName: String?): CallableSelection? {
    if (owner.typeParameters.isNotEmpty() || owner.isInner || owner.isValue ||
        owner.kind != ClassKind.CLASS || owner.visibility != PUBLIC) return null
    if (operation == ClassOperation.PRIMARY_CONSTRUCTOR || operation == ClassOperation.CONSTRUCTORS)
        return owner.constructorsFor(operation, singleName != null)
    if (!operation.selectsMembers) return null
    val values = mutableListOf<IrOverridableDeclaration<*>>()
    if (operation.properties && !values.addProperties(owner, operation, singleName)) return null
    if (operation.functions && !values.addFunctions(owner, operation, singleName)) return null
    if (singleName != null && values.size != 1) return null
    owner.sortMembers(values)
    return CallableSelection(values, singleName != null)
}

private fun IrClass.constructorsFor(operation: ClassOperation, single: Boolean): CallableSelection? {
    if (modality == Modality.ABSTRACT || modality == Modality.SEALED) return null
    if (operation == ClassOperation.PRIMARY_CONSTRUCTOR) {
        val primary = primaryConstructor ?: return null
        return if (primary.exposedAsFunction()) CallableSelection(listOf(primary), single = true) else null
    }
    val all = constructors.toList()
    if (all.any { !it.exposedAsFunction() } || (single && all.size != 1)) return null
    return CallableSelection(all, single)
}

private fun ClassOperation.accepts(fn: IrSimpleFunction): Boolean =
    extensions == null || extensions == fn.parameters.any { it.kind == IrParameterKind.ExtensionReceiver }

private fun ClassOperation.excludes(declaration: IrOverridableDeclaration<*>, name: String?): Boolean =
    (declaredOnly && declaration.isFakeOverride) || (name != null && declaration.name.asString() != name)

internal fun IndexScope.requiresParent(owner: IrClass, operation: ClassOperation, name: String?) =
    operation.selectsMembers && !operation.declaredOnly && missingInternals(owner).any { hidden ->
        val member = hidden.member
        !operation.excludes(member, name) && when (member) {
            is IrSimpleFunction -> operation.functions && operation.accepts(member)
            is IrProperty -> operation.properties && member.getter?.let { operation.accepts(it) } != false
        }
    }

private fun MutableList<IrOverridableDeclaration<*>>.addProperties(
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

private fun MutableList<IrOverridableDeclaration<*>>.addFunctions(
    owner: IrClass, operation: ClassOperation, name: String?,
): Boolean {
    for (fn in owner.declarations.filterIsInstance<IrSimpleFunction>()) {
        if (!fn.isInstanceMethod() || operation.excludes(fn, name) || !operation.accepts(fn)) continue
        if (!fn.exposedAsFunction() || fn.typeParameters.isNotEmpty() || fn.isSuspend) return false
        add(fn)
    }
    return true
}

/** Match MemberCoverage. Private declarations affect the owner but never an inheriting class. */
internal fun IrClass.coversMembers(operation: ClassOperation, inheritedOnly: Boolean = false): Boolean {
    if (!supportsCallableIndex() || typeParameters.isNotEmpty()) return false
    return declarations.all { entry ->
        if (inheritedOnly && entry is IrOverridableDeclaration<*> && DescriptorVisibilities.isPrivate(entry.visibility))
            return@all true
        when (entry) {
            is IrProperty -> !operation.properties || entry.supportsPropertyIndex()
            is IrSimpleFunction -> !operation.functions || !entry.isInstanceMethod() ||
                entry.supportsMethodIndex()
            else -> true
        }
    }
}
