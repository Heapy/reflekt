package io.heapy.reflekt.runtime

import io.heapy.reflekt.access.declarationOwner
import io.heapy.reflekt.index.fallback
import io.heapy.reflekt.invocation.Arguments
import io.heapy.reflekt.invocation.invokeSuspending
import io.heapy.reflekt.invocation.invokeSuspendingBy
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.invoker
import kotlin.coroutines.Continuation
import kotlin.reflect.*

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

/** Reuse the bound slots. Only an unindexed parent needs Full's own named argument keys. */
public fun callInherited(reference: KFunction<*>, args: Arguments, completion: Continuation<Any?>?): Any? {
    val parent = reference.invoker()
    // The existing argument array already ends with the original continuation.
    if (parent != null) return parent.dispatch(args, null)
    val full = fallback(requireNotNull(declarationOwner(reference)))
    return full.invokeInherited(reference, args, completion)
}
