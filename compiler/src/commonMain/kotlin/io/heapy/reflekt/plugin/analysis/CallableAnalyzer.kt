package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.ClassOperation
import io.heapy.reflekt.MemberKind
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
    val declared = operation.declaredOnly
    val extension = operation.extensions
    val combined = operation.selection == MemberKind.MEMBERS
    val values = mutableListOf<IrDeclaration>()
    if (operation == ClassOperation.PRIMARY_CONSTRUCTOR || operation == ClassOperation.CONSTRUCTORS) {
        if (owner.modality == Modality.ABSTRACT || owner.modality == Modality.SEALED) return null
        if (operation == ClassOperation.PRIMARY_CONSTRUCTOR) {
            val constructor = owner.primaryConstructor ?: return null
            if (constructor.visibility != PUBLIC) return null
            return CallableSelection(listOf(constructor), single = true)
        }
        for (ctor in owner.constructors) {
            if (ctor.visibility != PUBLIC) return null
            values += ctor
        }
    }
    if (combined || operation.selection == MemberKind.PROPERTIES) {
        for (prop in owner.declarations.filterIsInstance<IrProperty>()) {
            if (declared && prop.isFakeOverride) continue
            if (singleName != null && prop.name.asString() != singleName) continue
            val getter = prop.getter ?: return null
            val hasReceiver = getter.parameters.any { it.kind == IrParameterKind.ExtensionReceiver }
            if (!combined && hasReceiver != extension) continue
            if (getter.visibility != PUBLIC || prop.isDelegated || (prop.isVar && prop.setter?.visibility != PUBLIC) ||
                getter.parameters.any { it.kind == IrParameterKind.Context }) return null
            values += prop
        }
    }
    if (combined || operation.selection == MemberKind.FUNCTIONS) {
        val includeAll = extension == null
        for (fn in owner.declarations.filterIsInstance<IrSimpleFunction>()) {
            if (fn.correspondingPropertySymbol != null || (declared && fn.isFakeOverride)) continue
            if (singleName != null && fn.name.asString() != singleName) continue
            if (fn.parameters.firstOrNull()?.kind != IrParameterKind.DispatchReceiver) continue
            if (!includeAll && fn.parameters.any { it.kind == IrParameterKind.ExtensionReceiver } != extension) continue
            if (fn.visibility != PUBLIC || fn.typeParameters.isNotEmpty() || fn.isSuspend ||
                fn.parameters.any { it.kind == IrParameterKind.Context }) return null
            values += fn
        }
    }
    if (singleName != null && values.size != 1) return null
    return CallableSelection(values, singleName != null)
}
