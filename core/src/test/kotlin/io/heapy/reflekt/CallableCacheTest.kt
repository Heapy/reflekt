package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.resolution.resolveCallable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.typeOf
import kotlin.test.*

class CallableCacheTest {
    class Owner(val id: Int) {
        fun read() = id
    }

    private fun reference(id: Int) = FunctionReferenceImpl(0, Owner::class.java, "item$id", "item$id()I", 0)

    @Test fun warmMetadataReadsSkipDeclarationLookupAndKeepBoundReceiversLocal() {
        var owners = 0
        val signature = "read()I"
        val canonical = object : FunctionReferenceImpl(1, Owner::class.java, "read", signature, 0) {
            override fun getOwner() = super.getOwner().also { owners++ }
        }
        val index = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Owner::class, "", "", null, 0, null) { builder ->
                    builder.add(canonical, typeOf<(Owner) -> Int>(), 0, emptyList()) { (it[0] as Owner).read() }
                    builder.plainParameter(null, ParameterModifiers.INSTANCE)
                }
            }
        }))
        val target = assertNotNull(index.resolveCallable(canonical))
        val first = owners
        assertTrue(first > 0)
        repeat(5) { assertSame(target.returnType, index.resolveCallable(canonical)?.returnType) }
        assertEquals(first, owners)
        assertNull(index.resolveCallable(canonical, setter = true))

        var reads = 0
        val bound = object : FunctionReferenceImpl(0, Owner(17), Owner::class.java, "read", signature, 0) {
            override fun getBoundReceiver() = super.getBoundReceiver().also { reads++ }
        }
        assertEquals(17, assertNotNull(index.resolveCallable(bound)).call())
        assertEquals(1, reads)
        assertNull(index.calls[bound])
    }

    @Test fun collisionsAndConcurrentEvictionsCannotChangeTheResolvedDeclaration() {
        val references = List(1024, ::reference)
        val provider = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Owner::class, "", "", null, 0, null) { builder ->
                    for ((id, reference) in references.withIndex()) {
                        builder.add(reference, typeOf<() -> Int>(), 0, emptyList()) { id }
                    }
                }
            }
        }
        val index = Lookup(listOf(provider))
        val first = references.first()
        val target = assertNotNull(index.resolveCallable(first))
        assertSame<Any?>(target, index.calls[first], "A canonical handle must populate the identity cache")
        val duplicate = reference(0)
        assertSame(target, index.resolveCallable(duplicate))
        assertNull(index.calls[duplicate])
        assertSame<Any?>(target, index.calls[first], "An equal noncanonical handle cannot displace the cached handle")

        val workers = Executors.newFixedThreadPool(16)
        val ready = CountDownLatch(1)
        try {
            val tasks = List(16) { thread ->
                workers.submit {
                    ready.await()
                    repeat(2048) { i ->
                        val id = (i * 13 + thread * 61) % references.size
                        assertEquals(id, index.resolveCallable(references[id])!!.call())
                    }
                }
            }
            ready.countDown()
            tasks.forEach { it.get() }
        } finally {
            workers.shutdownNow()
        }
        val equivalent = reference(10)
        assertEquals(10, index.resolveCallable(equivalent)!!.call())
        assertNull(index.calls[equivalent])
    }

    @Test fun aBoundReferenceIsNeverPublishedEvenWhenOfferedAsACanonicalHandle() {
        val ref = Owner(1)::read
        val target = buildMetadata {
            add(ref, typeOf<() -> Int>(), 0, emptyList()) { ref() }
        }.functions.getValue(ref)
        val cache = CallableCache()
        cache.remember(ref as CallableReference, target)
        assertNull(cache[ref])
    }
}
