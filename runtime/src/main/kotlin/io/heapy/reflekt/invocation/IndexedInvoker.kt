package io.heapy.reflekt.invocation

import io.heapy.reflekt.Arguments
import kotlin.coroutines.Continuation
import kotlin.reflect.KFunction

/** A canonical declaration or an ephemeral view with a bound receiver. */
internal sealed interface IndexedInvoker : KFunction<Any?> {
    val declaration: GeneratedFunction
    val receiver: Any?

    fun dispatch(args: Arguments, continuation: Continuation<Any?>? = null): Any? =
        declaration.invoke(declaration.positional(args, receiver, continuation))

    fun <P> dispatchBy(args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>? = null): Any? =
        declaration.invoke(declaration.named(args, keys, receiver, continuation))
}
