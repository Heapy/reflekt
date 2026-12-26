package io.heapy.reflekt.index

import io.heapy.reflekt.invocation.GeneratedFunction
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.jvm.internal.CallableReference

/** Per-index hint for canonical unbound handles. Collisions evict a hint and never alter resolution. */
internal class CallableCache {
    private val slots = AtomicReferenceArray<GeneratedFunction?>(256)

    private fun slot(reference: CallableReference): Int =
        System.identityHashCode(reference) and (slots.length() - 1)

    operator fun get(reference: CallableReference): GeneratedFunction? {
        val candidate = slots[slot(reference)]
        return candidate?.takeIf { it.reference === reference }
    }

    fun remember(reference: CallableReference, target: GeneratedFunction) {
        if (reference === target.reference && reference.boundReceiver === CallableReference.NO_RECEIVER) {
            slots.lazySet(slot(reference), target)
        }
    }
}
