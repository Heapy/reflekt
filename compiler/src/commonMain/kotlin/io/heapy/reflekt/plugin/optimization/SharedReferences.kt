package io.heapy.reflekt.plugin.optimization

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrTypeParameterSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.java.JvmAbi
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.resolve.jvm.JvmClassName

/** Share the reference class only where its JVM signature is unambiguous before backend lowering. */
internal class SharedReferences(plugin: IrPluginContext) {
    private val types = plugin.irBuiltIns
    private val readers = mutableSetOf<IrProperty>()
    private val properties = mutableMapOf<IrClass, Map<IrType, IrProperty?>>()

    // Keep a typed getter when a read in this file singles it out. A change in another file
    // must never change this provider, and an ambiguous read must not expand an entire table.
    fun read(call: IrCall, file: IrFile) {
        val handle = call.arguments.firstOrNull()?.type as? IrSimpleType ?: return
        if (handle.classifier != types.kProperty1Class || handle.arguments.size != 2) return
        val owner = handle.arguments[0].typeOrNull?.classOrNull?.owner ?: return
        if (owner.fileOrNull !== file) return
        val result = handle.arguments[1].typeOrNull ?: return
        val candidates = properties.getOrPut(owner) {
            buildMap {
                for (property in owner.properties) {
                    val type = property.getter?.returnType ?: continue
                    put(type, if (type in this) null else property)
                }
            }
        }
        candidates[result]?.let(readers::add)
    }

    private val record = FqName("kotlin.jvm.JvmRecord")

    private fun collectionDescriptor(type: IrClassSymbol): String? = when (type) {
        types.listClass, types.mutableListClass -> "Ljava/util/List;"
        types.collectionClass, types.mutableCollectionClass -> "Ljava/util/Collection;"
        types.setClass, types.mutableSetClass -> "Ljava/util/Set;"
        types.mapClass, types.mutableMapClass -> "Ljava/util/Map;"
        types.iteratorClass, types.mutableIteratorClass -> "Ljava/util/Iterator;"
        types.listIteratorClass, types.mutableListIteratorClass -> "Ljava/util/ListIterator;"
        else -> null
    }

    private fun descriptor(type: IrType, owner: IrClass): String? {
        // Only type parameters erased to Object pass supported(). Keep the full type in GenericTokens.
        if (type.classifierOrNull is IrTypeParameterSymbol) return "Ljava/lang/Object;"
        val classifier = type.classOrNull ?: return null
        return when {
            classifier == types.stringClass -> "Ljava/lang/String;"
            classifier == types.anyClass -> "Ljava/lang/Object;"
            classifier == owner.symbol -> "L" + JvmClassName.byClassId(owner.classId ?: return null).internalName + ";"
            type.isNullable() -> collectionDescriptor(classifier)
            classifier == types.booleanClass -> "Z"
            classifier == types.byteClass -> "B"
            classifier == types.charClass -> "C"
            classifier == types.shortClass -> "S"
            classifier == types.intClass -> "I"
            classifier == types.longClass -> "J"
            classifier == types.floatClass -> "F"
            classifier == types.doubleClass -> "D"
            else -> collectionDescriptor(classifier)
        }
    }

    private fun IrClass.isSimpleOwner(): Boolean =
        kind == ClassKind.CLASS && visibility == PUBLIC && !isValue && !isInner && typeParameters.isEmpty()

    private fun supported(target: IrFunction, owner: IrClass): Boolean {
        if (!owner.isSimpleOwner()) return false
        if (target.parameters.size > 2 || target.visibility != PUBLIC || target.isSuspend || target.isInline ||
            target.annotations.isNotEmpty()) return false
        if (target.typeParameters.any { it.isReified || it.superTypes.singleOrNull()?.classOrNull != types.anyClass }) {
            return false
        }
        return target !is IrSimpleFunction ||
            (target.dispatchReceiverParameter != null && !target.isFakeOverride && target.overriddenSymbols.isEmpty())
    }

    // Let the Kotlin backend name record accessors, which omit the usual get prefix.
    private fun IrProperty.isSimpleGetter(target: IrFunction, owner: IrClass) =
        !isVar && !isDelegated && annotations.isEmpty() && backingField?.annotations.isNullOrEmpty() &&
            getter === target && target.parameters.size == 1 && !owner.hasAnnotation(record)

    fun signature(target: IrFunction, owner: IrClass, property: IrProperty?): String? {
        if (!supported(target, owner)) return null
        if (property != null && (property in readers || !property.isSimpleGetter(target, owner))) return null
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
