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
        val grow = size >= old.length() / 2
        if (probe(old, target.reference, if (grow) null else target) != null) return
        if (grow) {
            // A failed resize must leave an empty slot for readers, even after repeated retries.
            val next = AtomicReferenceArray<GeneratedFunction?>(old.length() * 2)
            for (i in 0 until old.length()) {
                val entry = old[i] ?: continue
                probe(next, entry.reference, entry)
            }
            probe(next, target.reference, target)
            slots = next
        }
        size++
    }

    // A missing key returns null, optionally filling the first empty slot under the writer lock.
    private fun probe(
        table: AtomicReferenceArray<GeneratedFunction?>, key: Any, insert: GeneratedFunction?,
    ): GeneratedFunction? {
        val mask = table.length() - 1
        // Scan the first two handles linearly. The third insert moves them to a hashed table.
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
