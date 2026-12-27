package io.heapy.reflekt.invocation

import kotlin.coroutines.Continuation
import kotlin.reflect.KFunction

/** A canonical declaration or an ephemeral view with a bound receiver. */
public sealed interface IndexedInvoker : KFunction<Any?> {
    public fun dispatch(args: Arguments, continuation: Continuation<Any?>? = null): Any?
    public fun <P> dispatchBy(
        args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>? = null, useOverrideDefaults: Boolean = true,
    ): Any?
}
