package io.heapy.reflekt.runtime

import io.heapy.reflekt.access.declarationOwner
import io.heapy.reflekt.index.fallback
import io.heapy.reflekt.invocation.Arguments
import io.heapy.reflekt.resolution.invoker
import kotlin.coroutines.Continuation
import kotlin.reflect.KFunction

/** Reuse the bound slots. Only an unindexed parent needs Full's own named argument keys. */
public fun callInherited(reference: KFunction<*>, args: Arguments, completion: Continuation<Any?>?): Any? {
    val parent = reference.invoker()
    // The existing argument array already ends with the original continuation.
    if (parent != null) return parent.dispatch(args, null)
    val full = fallback(requireNotNull(declarationOwner(reference)))
    return full.invokeInherited(reference, args, completion)
}
