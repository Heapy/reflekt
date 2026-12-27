package io.heapy.reflekt.invocation

import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter

/** A canonical declaration or an ephemeral view with a bound receiver. */
public sealed interface IndexedInvoker : KFunction<Any?> {
    public fun dispatch(args: Arguments, continuation: Continuation<Any?>?): Any?
    public fun <P> dispatchBy(
        args: Map<P, Any?>, keys: List<P>, continuation: Continuation<Any?>?, useOverrideDefaults: Boolean,
    ): Any?

    public suspend fun invokeSuspending(args: Arguments): Any? {
        if (!isSuspend) return dispatch(args, null)
        return suspendCoroutineUninterceptedOrReturn { continuation -> dispatch(args, continuation) }
    }

    public suspend fun invokeSuspendingBy(args: Map<KParameter, Any?>): Any? {
        if (!isSuspend) return dispatchBy(args, parameters, null, useOverrideDefaults = true)
        return suspendCoroutineUninterceptedOrReturn { continuation -> dispatchBy(args, parameters, continuation, useOverrideDefaults = true) }
    }
}
