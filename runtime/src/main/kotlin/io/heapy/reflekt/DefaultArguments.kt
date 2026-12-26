package io.heapy.reflekt

import kotlin.reflect.KFunction

// Match KCallable.call directly, including the trailing continuation of a suspend call.
internal typealias Arguments = Array<out Any?>

internal object Missing
fun isArgumentOmitted(args: Arguments, index: Int) = args[index] === Missing

private fun KFunction<*>.provided(args: Arguments) = buildMap {
    parameters.forEachIndexed { index, parameter ->
        if (!isArgumentOmitted(args, index)) put(parameter, args[index])
    }
}

/** Inherited defaults belong to the declaration that introduced them. Dispatch on the original instance. */
fun callInherited(reference: KFunction<*>, args: Arguments): Any? =
    indexedFunction(reference).run { callBy(provided(args)) }

suspend fun callInheritedSuspend(reference: KFunction<*>, args: Arguments): Any? =
    indexedCallSuspendBy(reference, indexedFunction(reference).provided(args))
