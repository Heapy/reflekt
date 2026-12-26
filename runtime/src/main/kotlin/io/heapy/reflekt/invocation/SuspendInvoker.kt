package io.heapy.reflekt.invocation

import io.heapy.reflekt.Arguments
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.reflect.KParameter

internal suspend fun IndexedInvoker.invokeSuspending(args: Arguments): Any? {
    if (!isSuspend) return dispatch(args)
    return suspendCoroutineUninterceptedOrReturn { continuation -> dispatch(args, continuation) }
}

internal suspend fun IndexedInvoker.invokeSuspendingBy(args: Map<KParameter, Any?>): Any? {
    if (!isSuspend) return dispatchBy(args, parameters)
    return suspendCoroutineUninterceptedOrReturn { continuation -> dispatchBy(args, parameters, continuation) }
}
