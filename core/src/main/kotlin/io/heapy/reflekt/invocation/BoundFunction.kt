package io.heapy.reflekt.invocation

import kotlin.reflect.KParameter

@OptIn(ExperimentalContextParameters::class)
internal class BoundFunction(
    override val declaration: GeneratedFunction, private val receiver: Any?, private val contexts: Arguments?,
    identity: Any?, @JvmField val guard: ((GeneratedFunction) -> Unit)?,
) : InvocationView() {
    constructor(declaration: GeneratedFunction, receiver: Any?) : this(declaration, receiver, null, receiver, null)

    override fun checkAccess() { guard?.invoke(declaration) }

    // At the JVM boundary, dispatch precedes captured contexts and an extension follows them.
    private val contextStart = if (declaration.parameters.firstOrNull()?.kind == KParameter.Kind.INSTANCE) 1 else 0
    private val receiverSlot = when {
        receiver === kotlin.jvm.internal.CallableReference.NO_RECEIVER -> -1
        contextStart == 1 -> 0
        else -> contexts?.size ?: 0
    }
    override val parameters = parameterKeys(declaration.parameters, identity, receiverSlot, contexts != null)

    /** Named calls fill the unbound slots from their parameter map after the captured slots. */
    fun fill(values: Array<Any?>, positional: Arguments?) {
        if (receiverSlot >= 0) values[receiverSlot] = receiver
        contexts?.copyInto(values, contextStart)
        if (positional != null) for (i in parameters.indices) values[physical(i)] = positional[i]
    }

    fun physical(index: Int): Int = (parameters[index] as ViewParameter).original.index
}
