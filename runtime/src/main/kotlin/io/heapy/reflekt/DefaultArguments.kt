package io.heapy.reflekt

import io.heapy.reflekt.access.declarationOwner
import io.heapy.reflekt.platform.fallback
import io.heapy.reflekt.resolution.invoker
import kotlin.reflect.KFunction

private fun provider(reference: KFunction<*>) = fallback(requireNotNull(declarationOwner(reference)))

/** Reuse the bound slots. Only an unindexed parent needs Full's own named argument keys. */
public fun callInherited(reference: KFunction<*>, args: Arguments): Any? {
    val parent = reference.invoker()
    if (parent != null) return parent.dispatch(args, null)
    return reference.callBy(provider(reference).inheritedArguments(reference, args))
}

public suspend fun callInheritedSuspend(reference: KFunction<*>, args: Arguments): Any? {
    val parent = reference.invoker()
    // The existing argument array already ends with the original continuation.
    if (parent != null) return parent.dispatch(args, null)
    val full = provider(reference)
    return full.callSuspendBy(reference, full.inheritedArguments(reference, args))
}
