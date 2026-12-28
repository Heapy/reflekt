package io.heapy.reflekt.index

import io.heapy.reflekt.invocation.GeneratedFunction
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.jvm.internal.CallableReference

/** Only canonical unbound handles already owned by this index may enter the table. */
internal class CallableCache {
    @Volatile private var slots = AtomicReferenceArray<GeneratedFunction?>(4)
    private var size = 0

    operator fun get(reference: CallableReference): GeneratedFunction? = probe(slots, reference, null)

    fun remember(reference: CallableReference, target: GeneratedFunction, receiver: Any?) {
        if (reference === target.reference && receiver === CallableReference.NO_RECEIVER) {
            add(target)
        }
    }

    // Entries never move in a published array. Readers may finish in the old array during growth.
    @Synchronized private fun add(target: GeneratedFunction) {
        val old = slots
        if (probe(old, target.reference, target) != null) return
        size++
        if (size <= old.length() / 2) return
        val next = AtomicReferenceArray<GeneratedFunction?>(old.length() * 2)
        for (i in 0 until old.length()) {
            val entry = old[i] ?: continue
            probe(next, entry.reference, entry)
        }
        slots = next
    }

    // A missing key returns null, optionally filling the first empty slot under the writer lock.
    private fun probe(
        table: AtomicReferenceArray<GeneratedFunction?>, key: Any, insert: GeneratedFunction?,
    ): GeneratedFunction? {
        val mask = table.length() - 1
        // The initial table holds at most two handles. Its third insert rehashes all
        // three and leaves a free slot for readers still probing the retired array.
        var position = if (mask == 3) 0 else System.identityHashCode(key) and mask
        while (true) {
            val value = table[position]
            if (value == null) {
                if (insert != null) table.lazySet(position, insert)
                return null
            }
            if (value.reference === key) return value
            position = (position + 1) and mask
        }
    }
}
