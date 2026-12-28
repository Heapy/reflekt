package stress

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.index.CallableCache
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.invocation.PairInvoker
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.sharedFunctionReference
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
    }.linkShared().functions.getValue(ref)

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

class MemberState(private val inherited: Boolean = false) {
    private val snapshots = arrayOfNulls<ClassMetadata>(2)
    private val handles = arrayOfNulls<Any>(2)
    // A plain JVM key, unlike a source reference, has no typed invoke. Its access view belongs to the reader.
    private val ref = if (inherited) FunctionReferenceImpl(1, javaClass, "value", "value()I", 0) else MemberState::value
    private val entry = TypeEntry(MemberState::class, emptyList(), emptyList(), null, ClassModifiers(0), null) {
        val payload = IntArray(1)
        it.add(ref, typeOf<(MemberState) -> Int>(), FUNCTION_PUBLIC, emptyList()) { payload[0] }
        it.parameter(null, PARAMETER_INSTANCE, emptyList())
        it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
        payload[0] = value()
    }

    fun value(): Int = 42

    fun read(actor: Int): Int {
        val table = if (actor == 0) entry.details else entry.constructorDetails
        snapshots[actor] = table
        if (!table.completeness.members || table.functions.size != 1) return -1
        val target = entry.unique("value")
        if (inherited) {
            if (target != null) return -4
            val view = entry.members.restricted("value") ?: return -5
            handles[actor] = view
            return view.call(this) as Int
        }
        handles[actor] = target ?: return -2
        return if (target === table.functions[ref]) target.call(this) as Int else -3
    }

    fun sameSnapshot() = snapshots[0] === snapshots[1] && snapshots[0] === entry.details &&
        handles[0] != null && handles[1] != null && (handles[0] === handles[1]) != inherited
}

class RetainedState {
    private val snapshots = arrayOfNulls<ClassMetadata>(2)
    private val handle = sharedFunctionReference(RetainedState::class, "plus", "plus(I)I", 2) as SharedFunction
    private val entry = TypeEntry(RetainedState::class, emptyList(), emptyList(), null, ClassModifiers(0), null) {
        val payload = IntArray(1)
        it.addPlain(handle, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<RetainedState>(), typeOf<Int>(),
            PairInvoker { _, delta -> payload[0] + (delta as Int) })
        it.plainParameter(null, PARAMETER_INSTANCE)
        it.plainParameter("delta", PARAMETER_VALUE)
        it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
        payload[0] = 41
    }

    fun read(actor: Int): Int {
        val table = if (actor == 0) entry.details else entry.constructorDetails
        snapshots[actor] = table
        val target = table.functions[handle] ?: return -1
        if (target !== handle.canonical || target !== entry.unique("plus")) return -2
        if (target.call(this, 1) != 42) return -3
        return handle.invoke(this, 1) as Int
    }

    fun sameSnapshot() = snapshots[0] === snapshots[1] && snapshots[0] === entry.details &&
        entry.details.functions[handle] === handle.canonical
}

class AccessState {
    private val ref = FunctionReferenceImpl(0, javaClass, "read", "read()I", 0)
    private val table = buildMetadata {
        add(ref, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { 42 }
    }.linkShared()
    private val shared = table.expose(ref)
    private val peer = table.expose(ref)

    init { check(shared == peer && shared !== peer) }

    fun grant() { setIndexedAccessible(shared, true) }

    fun read(): Int = when {
        indexedAccessible(peer) -> -1
        indexedAccessible(shared) -> shared.call() as Int
        else -> 0
    }
}
