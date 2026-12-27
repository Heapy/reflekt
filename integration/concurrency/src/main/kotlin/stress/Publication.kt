package stress

import io.heapy.reflekt.access.CheckedFunction
import io.heapy.reflekt.index.CallableCache
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.setIndexedAccessible
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.typeOf

class CacheState {
    private val cache = CallableCache()
    private val ref = FunctionReferenceImpl(0, javaClass, "read", "read()I", 0)
    private var value = 0
    private val target = buildMetadata {
        add(ref, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { value }
    }.functions.getValue(ref)

    fun publish() {
        // A non-final payload written by the actor must become visible with the entry.
        value = 42
        cache.remember(ref, target, CallableReference.NO_RECEIVER)
    }

    fun read(): Int {
        val result = cache[ref] ?: return -1
        return if (result === target) result.call() as Int else -2
    }
}

class MemberState {
    private val snapshots = arrayOfNulls<ClassMetadata>(2)
    private val ref = FunctionReferenceImpl(0, javaClass, "read", "read()I", 0)
    private val entry = TypeEntry(MemberState::class, emptyList(), emptyList(), null, ClassModifiers(0), null) {
        val payload = IntArray(1)
        it.add(ref, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { payload[0] }
        it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
        payload[0] = 42
    }

    fun read(actor: Int): Int {
        val table = if (actor == 0) entry.details else entry.constructorDetails
        snapshots[actor] = table
        if (!table.completeness.members || table.functions.size != 1) return -1
        val target = entry.unique("read") ?: return -2
        return if (target === table.functions[ref]) target.call() as Int else -3
    }

    fun sameSnapshot() = snapshots[0] === snapshots[1] && snapshots[0] === entry.details
}

class AccessState {
    private val ref = FunctionReferenceImpl(0, javaClass, "read", "read()I", 0)
    private val target = buildMetadata {
        add(ref, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { 42 }
    }.functions.getValue(ref)
    private val shared = CheckedFunction(target)
    private val peer = CheckedFunction(target)

    init { check(shared == peer && shared !== peer) }

    fun grant() { setIndexedAccessible(shared, true) }

    fun read(): Int = when {
        indexedAccessible(peer) -> -1
        indexedAccessible(shared) -> shared.call() as Int
        else -> 0
    }
}
