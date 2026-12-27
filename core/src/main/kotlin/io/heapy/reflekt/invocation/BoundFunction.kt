package io.heapy.reflekt.invocation

import kotlin.coroutines.Continuation
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter

private class BoundParameter(private val original: KParameter, private val receiver: Any?) : KParameter by original {
    override val index get() = original.index - 1

    override fun equals(other: Any?) = this === other ||
        (other is BoundParameter && original == other.original && receiver == other.receiver)

    // Kotlin's named-argument keys never execute a user receiver's hashCode.
    override fun hashCode() = original.hashCode()
    override fun toString() = original.toString()
}

/** Bound receivers and access grants belong to a single view. Only its declaration can enter a cache. */
internal abstract class InvocationView(
    val declaration: GeneratedFunction, private val receiver: Any?,
) : IndexedInvoker, KFunction<Any?> by declaration {
    private val guard get() = if (receiver === kotlin.jvm.internal.CallableReference.NO_RECEIVER) this else null
    open fun checkAccess() = Unit

    override fun dispatch(args: Arguments, continuation: Continuation<Any?>?): Any? =
        declaration.invoke(declaration.positional(args, receiver, continuation, guard))

    override fun <P> dispatchBy(args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?): Any? =
        declaration.named(args, keys, receiver, continuation, guard)

    override fun call(vararg args: Any?) = dispatch(args)
    override fun callBy(args: Map<KParameter, Any?>) = dispatchBy(args, parameters)
}

internal class BoundFunction(declaration: GeneratedFunction, receiver: Any?) : InvocationView(declaration, receiver) {
    override val parameters: List<KParameter> = buildList {
        for (i in 1 until declaration.parameters.size) add(BoundParameter(declaration.parameters[i], receiver))
    }
}
