package io.heapy.reflekt

import io.heapy.reflekt.model.*
import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.CatalogBuilder
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektDirectory
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.TypeEntry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.typeOf
import kotlin.test.*

private fun sampleFunction() = "value"
private val sampleProperty get() = "property"

class IndexPublicationTest {
    private class A
    private class B

    private val types = listOf(A::class, B::class)
    private val reads = AtomicIntegerArray(types.size)
    private lateinit var index: Lookup

    @Test fun failedAggregateDiscardsEntriesEvenIfTheProviderKeepsItsSink() = failedAttempt(false)

    @Test fun failedFileDiscardsEntriesEvenIfTheProviderKeepsItsSink() = failedAttempt(true)

    private fun failedAttempt(linked: Boolean) {
        val failure = LinkageError("provider failed after its first type")
        lateinit var leaked: CatalogBuilder
        var attempts = 0
        val registrar = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                if (++attempts == 1) {
                    leaked = sink as CatalogBuilder
                    sink.addType(A::class, "", "", null, 0, null) {}
                    throw failure
                }
                sink.addType(B::class, "", "", null, 0, null) {}
            }
        }
        val provider = if (!linked) registrar else object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String) = 0
            override fun provider(index: Int) = registrar
        }
        val lookup = Lookup(listOf(provider))
        assertSame(failure, assertFailsWith<LinkageError> { lookup.entry(B::class) })
        assertNull(leaked.find(A::class.qualifiedName!!))
        leaked.addType(B::class, "", "", null, 0, null) {}
        assertNull(leaked.find(B::class.qualifiedName!!))
        val winner = assertNotNull(lookup.entry(B::class))
        assertSame(winner, lookup.all.types[B::class])
        assertNull(lookup.entry(A::class))
        assertEquals(2, attempts)
    }

    private fun setup(onFile: () -> Unit = {}, onRegister: (Int) -> Unit = {}) {
        index = Lookup(listOf(object : ReflektDirectory(types.size) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String): Int {
                onFile()
                return types.indexOfFirst { it.qualifiedName == name }
            }
            override fun provider(index: Int) = object : ReflektIndex {
                override fun formatVersion() = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    reads.incrementAndGet(index)
                    sink.addType(types[index], "", "", null, CLASS_CONCRETE, null) {}
                    onRegister(index)
                }
            }
        }))
    }

    @Test fun discoveryCompletesBetweenFileSelectionAndPublication() {
        setup(onFile = { index.all })
        val entry = assertNotNull(index.entry(A::class))
        assertSame(index.all.types[A::class], entry)
        assertEquals(1, reads[0])
    }

    @Test fun nestedRequestForLaterFileReusesItsHandleAfterDiscovery() {
        var entry: TypeEntry? = null
        setup { if (it == 0) entry = index.entry(B::class) }
        val catalog = index.all
        assertSame(assertNotNull(entry), catalog.types[B::class])
        assertEquals(1, reads[1])
        assertEquals(types, catalog.types.keys.toList())
    }

    @Test fun nestedRequestForEarlierFileReusesTheAlreadyRegisteredType() {
        var entry: TypeEntry? = null
        setup { if (it == 1) entry = index.entry(A::class) }
        val catalog = index.all
        assertSame(assertNotNull(entry), catalog.types[A::class])
        assertEquals(1, reads[0])
    }

    @Test fun recursiveFileLoadCannotExposeAPartialRegistrationAndCanRetry() {
        setup { position ->
            if (reads[position] == 1) index.entry(types[1 - position])
        }
        assertFailsWith<IllegalStateException> { index.entry(A::class) }
        val entry = assertNotNull(index.entry(A::class))
        assertSame(entry, index.all.types[A::class])
        assertEquals(2, reads[0])
        assertEquals(2, reads[1])
    }

    @Test fun recursiveFullDiscoveryCannotPublishASecondCatalog() {
        setup { if (it == 0 && reads[0] == 1) index.all }
        assertFailsWith<IllegalStateException> { index.all }
        assertEquals(types, index.all.types.keys.toList())
        assertSame(index.all, index.all)
        assertEquals(2, reads[0])
    }

    @Test fun discoveryCannotVisitAFileThatIsAlreadyRegistering() {
        setup { if (it == 0 && reads[0] == 1) index.all }
        assertFailsWith<IllegalStateException> { index.entry(A::class) }
        assertEquals(1, reads[0])
        val entry = assertNotNull(index.entry(A::class))
        assertSame(entry, index.all.types[A::class])
        assertEquals(2, reads[0])
    }

    @Test fun aCycleBetweenWorkersFailsOneRequestAndFreesBothFilesForRetry() {
        assertPublicationUnlocked()
        val started = CountDownLatch(2)
        val workers = Executors.newFixedThreadPool(2) { task -> Thread(task).apply { isDaemon = true } }
        try {
            setup {
                if (reads[it] == 1) {
                    started.countDown()
                    assertPublicationUnlocked()
                    assertTrue(started.await(5, TimeUnit.SECONDS))
                    index.entry(types[1 - it])
                }
            }
            val requests = types.map { type ->
                workers.submit<Result<TypeEntry?>> { runCatching { checkedPublication { index.entry(type) } } }
            }
            val results = requests.map { it.awaitPublication(10) }
            val error = assertIs<IllegalStateException>(results.mapNotNull { it.exceptionOrNull() }.single())
            assertContains(error.message!!, "Recursive Reflekt")
            for (type in types) assertSame(assertNotNull(index.entry(type)), index.all.types[type])
            assertEquals(3, reads[0] + reads[1])
        } finally {
            workers.shutdownNow()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun failedDiscoveryPreservesSuccessfullyPublishedNestedHandles() {
        var entry: TypeEntry? = null
        val failure = IllegalArgumentException("index failed")
        setup {
            if (it == 1 && reads[1] == 1) {
                entry = index.entry(A::class)
                throw failure
            }
        }
        assertSame(failure, assertFailsWith<IllegalArgumentException> { index.all })
        assertSame(assertNotNull(entry), index.all.types[A::class])
        assertEquals(1, reads[0])
        assertEquals(2, reads[1])
    }

    @Test fun retainedFileSinksCannotAlterPartialOrCompleteMetadata() {
        lateinit var captured: IndexSink
        val function = ::sampleFunction
        val property = ::sampleProperty
        val file = object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String) = if (types.any { it.qualifiedName == name }) 0 else -1
            override fun provider(index: Int) = object : ReflektIndex {
                override fun formatVersion() = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    captured = sink
                    for (type in types) sink.addType(type, "original", "", null, 0, null) {}
                    sink.addFunction(function, "tag", typeOf<() -> String>(), {}, true, true)
                    sink.addProperty(property) {}
                }
            }
        }
        val lookup = Lookup(listOf(file))
        val first = assertNotNull(lookup.entry(A::class))
        captured.addType(B::class, "late", "", null, 0, null) {}
        captured.addFunction(function, "", typeOf<() -> String>(), {}, true, true)
        captured.addProperty(property) { error("late property replaced the original") }
        val second = assertNotNull(lookup.entry(B::class))
        assertEquals(listOf("original"), second.annotations)
        val catalog = lookup.all
        assertSame(first, catalog.types[A::class])
        assertSame(second, catalog.types[B::class])
        val entry = catalog.functions.single()
        assertSame(function, entry.function)
        assertEquals(typeOf<() -> String>(), entry.signature)
        assertTrue(entry.completeFacade)
        assertEquals((function as CallableReference).owner, entry.facade)
        assertEquals(listOf("tag"), entry.annotations)
        val entries = catalog.topLevel.values.single()
        assertEquals(2, entries.size)
        assertTrue(entries.values.all { it.value.annotations == null })
        assertFails { (entry.annotations as MutableList<*>).clear() }
        assertFails { (catalog.functions as MutableList<*>).clear() }
        assertFails { (entries as MutableMap<*, *>).clear() }
    }

    @Test fun registeringOneFileDoesNotBlockAnIndependentFile() = requestFromAnotherWorker(false)

    @Test fun discoveryDoesNotBlockAnIndependentFile() = requestFromAnotherWorker(true)

    private fun requestFromAnotherWorker(discover: Boolean) {
        val workers = Executors.newSingleThreadExecutor { task -> Thread(task).apply { isDaemon = true } }
        val started = CountDownLatch(1)
        try {
            var nested: TypeEntry? = null
            setup {
                if (it == 0) {
                    assertPublicationUnlocked()
                    val request = workers.submit<TypeEntry?> {
                        started.countDown()
                        checkedPublication { index.entry(B::class) }
                    }
                    assertTrue(started.await(5, TimeUnit.SECONDS))
                    nested = request.awaitPublication(5)
                }
            }
            assertNotNull(if (discover) index.all.types[A::class] else index.entry(A::class))
            assertSame(assertNotNull(nested), index.all.types[B::class])
        } finally {
            workers.shutdownNow()
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}
