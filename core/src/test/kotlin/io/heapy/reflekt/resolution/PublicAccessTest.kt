package io.heapy.reflekt.resolution

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.model.*
import java.lang.ref.WeakReference
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.reflect.KCallable
import kotlin.reflect.KFunction
import kotlin.reflect.typeOf
import kotlin.test.*

class PublicAccessTest {
    private class Receiver {
        fun read() = "ok"
        private fun hidden() = "hidden"
        fun bound() = this::hidden
        companion object {
            val reference = Receiver::hidden
        }
    }

    @Test fun aResolvedBoundReferenceUsesItsInvocationGrantForBothCallForms() {
        val index = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Receiver::class, "", "", null, 0, null) { builder ->
                    builder.add(Receiver.reference, typeOf<(Receiver) -> String>(), FUNCTION_PRIVATE, emptyList()) {
                        Receiver.reference(it[0] as Receiver)
                    }
                    builder.plainParameter(null, PARAMETER_INSTANCE)
                }
            }
        }))
        val receiver = Receiver()
        val first = receiver.bound()
        val other = receiver.bound()
        assertEquals(first, other)
        assertNotSame(first, other)
        fun resolve(call: kotlin.reflect.KFunction<*>) =
            assertNotNull(index.resolveCallable(call as kotlin.jvm.internal.CallableReference, setter = false))
        val view = resolve(first)
        val same = resolve(first)
        val distinct = resolve(other)
        assertFalse(indexedAccessible(view))
        assertFailsWith<IllegalAccessException> { view.call() }
        setIndexedAccessible(view, true)
        assertTrue(indexedAccessible(view))
        assertEquals("hidden", view.call())
        assertEquals("hidden", same.callBy(emptyMap()))
        assertFalse(indexedAccessible(distinct))
        assertFailsWith<IllegalAccessException> { distinct.call() }
        setIndexedAccessible(same, false)
        assertFalse(indexedAccessible(view))
        assertFailsWith<IllegalAccessException> { view.callBy(emptyMap()) }
    }

    @Test fun concurrentAccessUsesReferenceIdentityWithoutCallingUserCode() {
        val reference = object : KFunction<String> by Receiver()::read {
            override fun hashCode(): Int = error("user hash")
            override fun equals(other: Any?): Boolean = error("user equality")
        }
        val start = CyclicBarrier(8)
        val workers = Executors.newFixedThreadPool(start.parties)
        try {
            val tasks = List(start.parties) {
                workers.submit<Any> {
                    start.await(10, TimeUnit.SECONDS)
                    AccessKey.resolve(reference, 0)
                }
            }
            val grant = tasks.first().get(10, TimeUnit.SECONDS)
            for (task in tasks) assertSame(grant, task.get(10, TimeUnit.SECONDS))
            assertSame(grant, AccessKey.resolve(reference, 0))
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun equalReferencesCanHaveIndependentAccessFlags() {
        val receiver = Receiver()
        val first = receiver::read
        val second = receiver::read
        assertNotSame(first, second)
        assertEquals(first, second)
        AccessKey.resolve(first, 0)[first] = true
        assertTrue(AccessKey.resolve(first, 0)[first])
        assertFalse(AccessKey.resolve(second, 0)[second])
        AccessKey.resolve(second, 0)[second] = true
        AccessKey.resolve(first, 0)[first] = false
        assertFalse(AccessKey.resolve(first, 0)[first])
        assertTrue(AccessKey.resolve(second, 0)[second])
    }

    @Test fun theNextAccessLookupDrainsExpiredKeysWithoutRevokingAnEqualLiveReference() {
        val row = Receiver()
        val first = row::read
        val second = row::read
        assertEquals(first, second)
        val owner = AccessKey::class.java
        synchronized(owner) {
            val table = owner.getDeclaredField("grants").apply { isAccessible = true }.get(null) as Map<*, *>
            val old = AccessKey.resolve(first, 0)
            val live = AccessKey.resolve(second, 0)
            assertNotSame(old, live)
            live[second] = true
            // Enqueue only this test's key. No dependence on GC timing or unrelated outstanding grants.
            val key = table.keys.filterIsInstance<WeakReference<*>>().single { it.get() === first }
            key.clear()
            assertTrue(key.enqueue())
            assertSame(live, AccessKey.resolve(second, 0))
            assertTrue(live[second])
            assertFalse(table.keys.any { it === key })
            assertNotSame(old, AccessKey.resolve(first, 0))
        }
    }

    @Test fun weakPermissionKeysRetainTheirHashButNeverConflateClearedReceivers() {
        // Exercise the private table's key contract deterministically, without triggering a GC or expiring live grants.
        val constructor = AccessKey::class.java
            .getDeclaredConstructor(KCallable::class.java).apply { isAccessible = true }
        fun key(target: KCallable<*>) = constructor.newInstance(target) as WeakReference<*>
        val row = Receiver()
        val first = row::read
        val second = row::read
        assertEquals(first, second)
        assertNotSame(first, second)
        val a = key(first)
        val b = key(first)
        val independent = key(second)
        assertEquals(System.identityHashCode(first), a.hashCode())
        assertEquals(System.identityHashCode(second), independent.hashCode())
        assertTrue(a.equals(a))
        assertTrue(a.equals(b))
        assertTrue(b.equals(a))
        assertFalse(a.equals(independent))
        assertFalse(a.equals(null))
        assertFalse(a.equals(first))
        a.clear()
        assertTrue(a.equals(a))
        assertFalse(a.equals(b))
        assertFalse(b.equals(a))
        b.clear()
        assertFalse(a.equals(b))
        assertEquals(System.identityHashCode(first), a.hashCode())
    }
}
