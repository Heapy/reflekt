package io.heapy.reflekt

import kotlin.reflect.KFunction

private fun KFunction<*>.provided(args: Arguments) = buildMap {
    parameters.forEachIndexed { index, parameter ->
        if (!isArgumentOmitted(args, index)) put(parameter, args[index])
    }
}

/** Inherited defaults belong to the declaration that introduced them. Dispatch on the original instance. */
public fun callInherited(reference: KFunction<*>, args: Arguments): Any? =
    indexedFunction(reference).run { callBy(provided(args)) }

public suspend fun callInheritedSuspend(reference: KFunction<*>, args: Arguments): Any? =
    indexedCallSuspendBy(reference, indexedFunction(reference).provided(args))
