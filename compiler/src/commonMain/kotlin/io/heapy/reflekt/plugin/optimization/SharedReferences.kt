package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.generation.wrapper
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.resolve.jvm.JvmClassName

/** Share the reference class only where its JVM signature is unambiguous before backend lowering. */
internal class SharedReferences(private val plugin: IrPluginContext, private val symbols: CompilerSymbols) {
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

    private fun signature(target: IrFunction, owner: IrClass, property: IrProperty?): String? {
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

    fun emit(
        builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrFunction, property: IrProperty?,
    ): IrExpression? = with(builder) {
        val owner = target.parent as? IrClass ?: return null
        val signature = signature(target, owner, property) ?: return null
        val fn = wrapper(plugin, parent, target, symbols = symbols)
        val type = types.functionN(fn.parameters.size).typeWith(fn.parameters.map { it.type } + fn.returnType)
        irCall(symbols.helper(if (property == null) "sharedFunction" else "sharedProperty")).apply {
            arguments[0] = IrClassReferenceImpl(startOffset, endOffset, types.kClassClass.starProjectedType,
                owner.symbol, owner.symbol.starProjectedType)
            arguments[1] = irString((property ?: target).name.asString())
            arguments[2] = irString(signature)
            arguments[3] = IrFunctionExpressionImpl(startOffset, endOffset, type, fn, IrStatementOrigin.LAMBDA)
        }
    }
}
