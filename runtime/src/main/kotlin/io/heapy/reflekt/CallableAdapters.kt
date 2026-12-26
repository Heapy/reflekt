package io.heapy.reflekt

import io.heapy.reflekt.resolution.invoker
import io.heapy.reflekt.invocation.invokeSuspending
import io.heapy.reflekt.invocation.invokeSuspendingBy
import kotlin.reflect.*
import io.heapy.reflekt.platform.fallback

public fun indexedInstanceParameter(reference: KCallable<*>): KParameter? =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.INSTANCE }

public fun indexedExtensionReceiverParameter(reference: KCallable<*>): KParameter? =
    indexedCallable(reference).parameters.singleOrNull { it.kind == KParameter.Kind.EXTENSION_RECEIVER }

public fun indexedValueParameters(reference: KCallable<*>): List<KParameter> =
    indexedCallable(reference).parameters.filter { it.kind == KParameter.Kind.VALUE }

public fun indexedFindParameterByName(reference: KCallable<*>, name: String): KParameter? =
    indexedCallable(reference).parameters.singleOrNull { it.name == name }

@Suppress("UNCHECKED_CAST")
public suspend fun <R> indexedCallSuspend(reference: KCallable<R>, vararg args: Any?): R {
    val function = reference.invoker() ?: return fallback.callSuspend(reference, args)
    return function.invokeSuspending(args) as R
}

@Suppress("UNCHECKED_CAST")
public suspend fun <R> indexedCallSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>): R {
    val function = reference.invoker() ?: return fallback.callSuspendBy(reference, args)
    return function.invokeSuspendingBy(args) as R
}
