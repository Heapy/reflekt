package io.heapy.reflekt.invocation

import io.heapy.reflekt.Arguments
import io.heapy.reflekt.Missing
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.CallableReference.NO_RECEIVER

/** Generated invokers consume the declaration's slots, including an optional trailing continuation. */
internal fun GeneratedFunction.positional(
    args: Arguments, receiver: Any?, continuation: Continuation<Any?>?,
): Arguments {
    val offset = if (receiver === NO_RECEIVER) 0 else 1
    val hasContinuation = isSuspend && continuation != null
    val count = parameters.size - offset + if (isSuspend && !hasContinuation) 1 else 0
    require(args.size == count) { "$name expects $count arguments, got ${args.size}" }
    if (offset == 0 && !hasContinuation) return args
    val values = arrayOfNulls<Any?>(parameters.size + if (isSuspend) 1 else 0)
    if (offset != 0) values[0] = receiver
    args.copyInto(values, offset)
    if (hasContinuation) values[parameters.size] = continuation
    return values
}

/** The keys can be Kotlin parameters, bound parameters or Lite adapters in declaration order. */
internal fun <P> GeneratedFunction.named(
    args: Map<P, Any?>, keys: List<P>, receiver: Any?, continuation: Continuation<Any?>?,
): Arguments {
    val offset = if (receiver === NO_RECEIVER) 0 else 1
    val values = arrayOfNulls<Any?>(parameters.size + if (isSuspend) 1 else 0)
    if (offset != 0) values[0] = receiver
    for (index in offset until parameters.size) {
        val parameter = parameters[index]
        val key = keys[index - offset]
        values[index] = when {
            key in args -> args[key]
            parameter.isOptional || parameter.isVararg -> Missing
            else -> throw IllegalArgumentException("Missing argument $parameter for $name")
        }
    }
    if (isSuspend) values[parameters.size] = requireNotNull(continuation) { "Use callSuspendBy for $name" }
    return values
}
