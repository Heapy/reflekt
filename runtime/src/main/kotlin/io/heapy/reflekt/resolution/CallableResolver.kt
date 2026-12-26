package io.heapy.reflekt.resolution

import io.heapy.reflekt.*
import io.heapy.reflekt.access.*
import io.heapy.reflekt.invocation.*
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*

// A hot call can reuse the catalog's own unbound reference without constructing its owner again.
// Collisions only evict a hint. Never retain caller-owned references, receivers or access grants.
private val recentFunctions = AtomicReferenceArray<GeneratedFunction>(256)

internal fun KCallable<*>.isIndexedHandle() =
    this is IndexedInvoker || lookup() != null

internal fun KCallable<*>.lookup(setter: Boolean = false): KFunction<Any?>? {
    val ref = this as? CallableReference ?: return checkedAccessor(this, setter)
    val unbound = ref.boundReceiver === CallableReference.NO_RECEIVER
    val slot = if (unbound && !setter) System.identityHashCode(this) and (recentFunctions.length() - 1) else -1
    if (slot >= 0) {
        val cached = recentFunctions[slot]
        if (cached?.reference === this) return cached
    }
    val owner = ref.owner
    val details = if (owner is KClass<*>) {
        val entry = lookup.entry(owner) ?: return null
        if (ref.name == "<init>") entry.constructorDetails else entry.details
    } else catalog.topLevel[owner]?.get(ref.signature)?.value
    if (details == null) return null
    val functions = if (setter) details.setters else details.functions
    if (unbound) {
        val result = functions[this] ?: return null
        if (slot >= 0 && result.reference === this) recentFunctions.lazySet(slot, result)
        return result
    }
    val function = functions.entries.firstOrNull { (key, _) ->
        key is CallableReference && key.signature == ref.signature
    }?.value ?: return null
    return BoundFunction(function, ref.boundReceiver)
}

internal fun KCallable<*>.invoker(): IndexedInvoker? {
    if (this is IndexedInvoker) return this
    checkedInvocation(this)?.let { return it }
    val resolved = lookup() ?: return null
    return resolved as? IndexedInvoker ?: checkedInvocation(resolved)
}
