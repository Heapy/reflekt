package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*

/** Descriptor resolution groups overloads at their first declaration, before
 * sorting the member list. A reference requests only its own group. */
internal class SignatureHeaders(val name: String, val property: Boolean) {
    val types = linkedSetOf<IrClass>()

    // On 2.5 a property group serves bound references only. The JVM group
    // combines function and property overload comparisons of the same name.
    val forEnumeration get() = !lookupJvmMethodAnnotations || !property

    fun add(method: IrSimpleFunction, include: (IrClass) -> Boolean) {
        for (slot in method.parameters) {
            if (slot.kind != IrParameterKind.DispatchReceiver) collect(slot.type, include)
        }
        collect(method.returnType, include)
    }

    private fun collect(type: IrType, include: (IrClass) -> Boolean) {
        if (type !is IrSimpleType) return
        val classifier = type.classOrNull?.owner ?: return
        if (include(classifier)) types += classifier
        for (argument in type.arguments) argument.typeOrNull?.let { collect(it, include) }
    }
}

internal fun IrClass.signatureHeaders(include: (IrClass) -> Boolean): List<SignatureHeaders> {
    val properties = linkedMapOf<String, SignatureHeaders>()
    val functions = linkedMapOf<String, SignatureHeaders>()
    for (row in declarations) {
        when (row) {
            is IrProperty -> {
                val getter = row.getter ?: continue
                val name = row.name.asString()
                properties.getOrPut(name) { SignatureHeaders(name, true) }.add(getter, include)
            }
            is IrSimpleFunction -> if (!lookupJvmMethodAnnotations) {
                val name = row.name.asString()
                functions.getOrPut(name) { SignatureHeaders(name, false) }.add(row, include)
            }
        }
    }
    return (properties.values + functions.values).filter { it.types.isNotEmpty() }
}
