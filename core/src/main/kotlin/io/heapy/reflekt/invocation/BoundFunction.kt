package io.heapy.reflekt.invocation

import kotlin.coroutines.Continuation
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter

internal class ViewParameter(
    @JvmField val original: KParameter, private val owner: Any?, override val index: Int,
) : KParameter by original {
    // A getter changes the callable identity without binding or reindexing any receiver.
    constructor(parameter: KParameter) : this(parameter, kotlin.jvm.internal.CallableReference.NO_RECEIVER, parameter.index)

    override fun equals(other: Any?) = this === other ||
        (other is ViewParameter && original == other.original && owner == other.owner)

    // Kotlin's named-argument keys never execute a user receiver's hashCode.
    override fun hashCode() = original.hashCode()
    override fun toString() = original.toString()
}

/** Bound receivers and access grants belong to a single view. Only its declaration can enter a cache. */
internal abstract class InvocationView(@JvmField val declaration: GeneratedFunction) :
    IndexedInvoker, KFunction<Any?> by declaration {
    open fun checkAccess() = Unit

    override fun dispatch(args: Arguments, continuation: Continuation<Any?>?): Any? =
        declaration.invoke(declaration.positional(args, continuation, this), args)

    override fun <P> dispatchBy(
        args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, useOverrideDefaults: Boolean,
    ): Any? =
        declaration.named(args, keys, continuation, this, useOverrideDefaults)

    // PropertyReference.callBy exposes a raw JVM Map. Only this view supplies the parameter keys.
    fun dispatchPropertyBy(args: Map<*, *>) = declaration.named(args, parameters, null, this, true)

    override fun call(vararg args: Any?) = dispatch(args, null)
    override fun callBy(args: Map<KParameter, Any?>) = dispatchBy(args, parameters, null, useOverrideDefaults = true)
}

@OptIn(ExperimentalContextParameters::class)
internal class BoundFunction(
    declaration: GeneratedFunction, private val receiver: Any?, private val contexts: Arguments?,
    identity: Any?, @JvmField val guard: ((GeneratedFunction) -> Unit)?,
) : InvocationView(declaration) {
    constructor(declaration: GeneratedFunction, receiver: Any?) : this(declaration, receiver, null, receiver, null)

    override fun checkAccess() { guard?.invoke(declaration) }

    // At the JVM boundary, dispatch precedes captured contexts and an extension follows them.
    private val contextStart = if (declaration.parameters.firstOrNull()?.kind == KParameter.Kind.INSTANCE) 1 else 0
    private val receiverSlot = when {
        receiver === kotlin.jvm.internal.CallableReference.NO_RECEIVER -> -1
        contextStart == 1 -> 0
        else -> contexts?.size ?: 0
    }
    override val parameters: List<KParameter> = buildList {
        for (parameter in declaration.parameters) {
            if (parameter.index == receiverSlot) continue
            if (contexts != null && parameter.kind == KParameter.Kind.CONTEXT) continue
            add(ViewParameter(parameter, identity, size))
        }
    }

    /** Named calls fill the unbound slots from their parameter map after the captured slots. */
    fun fill(values: Array<Any?>, positional: Arguments?) {
        if (receiverSlot >= 0) values[receiverSlot] = receiver
        contexts?.copyInto(values, contextStart)
        if (positional != null) for (i in parameters.indices) values[physical(i)] = positional[i]
    }

    fun physical(index: Int): Int = (parameters[index] as ViewParameter).original.index
}
