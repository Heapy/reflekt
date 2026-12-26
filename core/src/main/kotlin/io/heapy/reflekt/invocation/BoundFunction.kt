package io.heapy.reflekt.invocation

import kotlin.reflect.KFunction
import io.heapy.reflekt.Arguments
import kotlin.coroutines.Continuation
import kotlin.reflect.KParameter

private class BoundParameter(private val original: KParameter, private val receiver: Any?) : KParameter by original {
    override val index get() = original.index - 1

    override fun equals(other: Any?) = this === other ||
        (other is BoundParameter && original == other.original && receiver == other.receiver)

    // Kotlin's named-argument keys never execute a user receiver's hashCode.
    override fun hashCode() = original.hashCode()
    override fun toString() = original.toString()
}

/** A receiver belongs to this view only. It never becomes part of a declaration or cache key. */
internal class BoundFunction(
    private val declaration: GeneratedFunction, private val receiver: Any?,
) : IndexedInvoker, KFunction<Any?> by declaration {
    override val parameters: List<KParameter> = buildList {
        for (i in 1 until declaration.parameters.size) add(BoundParameter(declaration.parameters[i], receiver))
    }

    override fun dispatch(args: Arguments, continuation: Continuation<Any?>?): Any? =
        declaration.invoke(declaration.positional(args, receiver, continuation))

    override fun <P> dispatchBy(args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?): Any? =
        declaration.invoke(declaration.named(args, keys, receiver, continuation))

    override fun call(vararg args: Any?) = dispatch(args)
    override fun callBy(args: Map<KParameter, Any?>) = dispatchBy(args, parameters)
}
