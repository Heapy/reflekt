package io.heapy.reflekt.plugin.optimization

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.resolve.jvm.JvmClassName

/** Share the reference class only where its JVM signature is unambiguous before backend lowering. */
internal class SharedReferences(plugin: IrPluginContext) {
    private val types = plugin.irBuiltIns

    private fun descriptor(type: IrType, owner: IrClass): String? {
        val classifier = type.classOrNull ?: return null
        return when {
            classifier == types.stringClass -> "Ljava/lang/String;"
            classifier == types.anyClass -> "Ljava/lang/Object;"
            classifier == owner.symbol -> "L" + JvmClassName.byClassId(owner.classId ?: return null).internalName + ";"
            type.isNullable() -> null
            classifier == types.booleanClass -> "Z"
            classifier == types.byteClass -> "B"
            classifier == types.charClass -> "C"
            classifier == types.shortClass -> "S"
            classifier == types.intClass -> "I"
            classifier == types.longClass -> "J"
            classifier == types.floatClass -> "F"
            classifier == types.doubleClass -> "D"
            else -> null
        }
    }

    private fun supported(target: IrFunction, owner: IrClass): Boolean {
        if (owner.kind != ClassKind.CLASS || owner.visibility != PUBLIC || owner.isValue || owner.isInner ||
            owner.typeParameters.isNotEmpty()) return false
        if (target.parameters.size > 2 || target.visibility != PUBLIC || target.isSuspend || target.isInline ||
            target.typeParameters.isNotEmpty() || target.annotations.isNotEmpty()) return false
        return target !is IrSimpleFunction ||
            (target.dispatchReceiverParameter != null && !target.isFakeOverride && target.overriddenSymbols.isEmpty())
    }

    private fun IrProperty.isSimpleGetter(target: IrFunction) =
        !isVar && !isDelegated && annotations.isEmpty() && backingField?.annotations.isNullOrEmpty() &&
            getter === target && target.parameters.size == 1

    fun signature(target: IrFunction, owner: IrClass, property: IrProperty?): String? {
        if (!supported(target, owner) || property != null && !property.isSimpleGetter(target)) return null
        val name = property?.let { JvmAbi.getterName(it.name.asString()) } ?: target.name.asString()
        val result = when {
            target is IrConstructor || (property == null && target.returnType.isUnit()) -> "V"
            else -> descriptor(target.returnType, owner) ?: return null
        }
        val jvm = StringBuilder(name).append('(')
        for (parameter in target.parameters) {
            if (parameter.kind == IrParameterKind.DispatchReceiver) continue
            if (parameter.kind != IrParameterKind.Regular) return null
            jvm.append(descriptor(parameter.type, owner) ?: return null)
        }
        return jvm.append(')').append(result).toString()
    }
}
