package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.jvm.ir.findInterfaceImplementation
import org.jetbrains.kotlin.config.JvmDefaultMode
import org.jetbrains.kotlin.config.jvmDefaultMode
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.name.JvmStandardClassIds

// Full looks up the erased interface descriptor on the queried class. A generated
// forwarding method narrows only its receiver. The bridge itself casts generic values.
internal fun CompilerSymbols.dispatchBridge(
    plugin: IrPluginContext, visible: IrFunction, actual: IrFunction,
): IrClass? {
    if (visible !is IrSimpleFunction || !visible.isFakeOverride || actual !is IrSimpleFunction ||
        actual.isFakeOverride || actual.modality == Modality.ABSTRACT || actual.parentClassOrNull?.isInterface != true) return null
    var first: IrSimpleFunction = visible
    while (true) {
        first = first.overriddenSymbols.firstOrNull { !it.owner.parentAsClass.isInterface }?.owner ?: break
    }
    val owner = first.parentAsClass
    val binary = (owner.source as? KotlinJvmBinarySourceElement)?.binaryClass
    if (binary != null) {
        // A dependency can have been built in a different mode from its consumer.
        val methods = binaryMethods.getOrPut(owner) {
            val result = mutableMapOf<String, MutableList<String>>()
            binary.visitBinaryMethods { name, descriptor ->
                result.getOrPut(name.asString()) { mutableListOf() }.add(descriptor)
                null
            }
            result
        }
        return owner.takeIf { actual.definedIn(methods) }
    }
    val mode = plugin.languageVersionSettings.jvmDefaultMode
    if (first.findInterfaceImplementation(mode) != null) return owner
    if (first.findInterfaceImplementation(mode, allowJvmDefault = true) == null || actual.isFromJava()) return null
    val compatibility = when (mode) {
        JvmDefaultMode.NO_COMPATIBILITY -> owner.hasAnnotation(JvmStandardClassIds.JVM_DEFAULT_WITH_COMPATIBILITY_FQ_NAME)
        else -> !owner.hasAnnotation(JvmStandardClassIds.JVM_DEFAULT_WITHOUT_COMPATIBILITY_FQ_NAME)
    }
    return owner.takeIf { compatibility }
}
