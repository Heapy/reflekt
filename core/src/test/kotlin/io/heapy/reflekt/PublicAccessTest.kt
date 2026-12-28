package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.*
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
                    publicGrant(reference, 0)
                }
            }
            val grant = tasks.first().get(10, TimeUnit.SECONDS)
            for (task in tasks) assertSame(grant, task.get(10, TimeUnit.SECONDS))
            assertSame(grant, publicGrant(reference, 0))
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
        publicGrant(first, 0)[first] = true
        assertTrue(publicGrant(first, 0)[first])
        assertFalse(publicGrant(second, 0)[second])
        publicGrant(second, 0)[second] = true
        publicGrant(first, 0)[first] = false
        assertFalse(publicGrant(first, 0)[first])
        assertTrue(publicGrant(second, 0)[second])
    }
}
