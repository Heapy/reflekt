package io.heapy.reflekt.invocation

import kotlin.reflect.KParameter
import kotlin.reflect.KProperty
import kotlin.reflect.KType
import kotlin.jvm.internal.CallableReference

@OptIn(ExperimentalContextParameters::class)
internal class BoundFunction(
    override val declaration: GeneratedFunction, private val receiver: Any?, private val contexts: Arguments?,
    identity: Any?, @JvmField val guard: ((GeneratedFunction) -> Unit)?,
    private val reference: CallableReference? = null,
) : InvocationView() {
    constructor(declaration: GeneratedFunction, receiver: Any?) : this(declaration, receiver, null, receiver, null)

    override fun checkAccess() { guard?.invoke(declaration) }

    // At the JVM boundary, dispatch precedes captured contexts and an extension follows them.
    private val contextStart = if (declaration.slots.firstOrNull()?.kind == KParameter.Kind.INSTANCE) 1 else 0
    private val receiverSlot = when {
        receiver === CallableReference.NO_RECEIVER -> -1
        contextStart == 1 -> 0
        else -> contexts?.size ?: 0
    }
    // A bound member property still uses Full's descriptor reader on Kotlin 2.5.
    val descriptorProperty = receiverSlot == 0 && contextStart == 1 && declaration.reference is KProperty<*>
    val slots = parameterKeys(unboundKeys(), identity, receiverSlot, contexts != null)
    private fun unboundKeys(): List<KParameter> {
        if (fullReferences) return declaration.slots
        val descriptor = variableHeaders
        return if (descriptor?.boundOnly == true) descriptor.keys(declaration.slots) else declaration.localKeys
    }
    override val parameters get() = if (fullReferences) ParameterKeys.of(reference, slots, declaration.bits) else slots
    override val returnType: KType get() =
        if (fullReferences && reference != null && !declaration.isSetter && variableHeaders?.boundOnly == true)
            reference.returnType
        else super.returnType

    /** Named calls fill the unbound slots from their parameter map after the captured slots. */
    fun fill(values: Array<Any?>, positional: Arguments?) {
        if (receiverSlot >= 0) values[receiverSlot] = receiver
        contexts?.copyInto(values, contextStart)
        if (positional != null) for (i in slots.indices) values[physical(i)] = positional[i]
    }

    fun physical(index: Int): Int = (slots[index] as ViewParameter).original.index
}
