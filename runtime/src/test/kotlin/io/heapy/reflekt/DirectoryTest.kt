package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.*

class DirectoryTest {
    class Aa
    class BB

    private val models = listOf(Aa::class, BB::class)
    private val reads = mutableListOf<Int>()
    private val directory = object : ReflektDirectory(models.size) {
        override fun formatVersion() = IndexFormat.VERSION
        override fun file(name: String) = models.indexOfFirst { it.qualifiedName == name }
        override fun provider(index: Int) = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                reads += index
                sink.addType(models[index], "", "", null, ClassModifiers.CONCRETE, null) {}
            }
        }
    }

    @Test fun incompatibleProvidersFailBeforeRegistration() {
        val old = object : ReflektIndex {
            override fun formatVersion() = -1
            override fun register(sink: IndexSink) = error("Must not register an incompatible index")
        }
        val failure = assertFailsWith<IllegalArgumentException> { Lookup(listOf(old)) }
        assertContains(failure.message!!, "found -1")
    }

    @Test fun lookupLoadsOnlyTheMatchingFile() {
        val index = Lookup(listOf(directory))
        assertNull(index.find("unknown"))
        assertNull(index.entry(String::class))
        assertTrue(reads.isEmpty())
        assertEquals(BB::class, index.find(BB::class.qualifiedName!!))
        val b = index.entry(BB::class)
        assertNotNull(b)
        assertEquals(listOf(1), reads)
        assertEquals(models, index.all.types.keys.toList())
        assertSame(b, index.all.types[BB::class])
        assertSame(b, index.entry(BB::class))
        assertEquals(listOf(1, 0), reads)
    }

    @Test fun concurrentLookupsPublishOneEntryAndRetainTheSameHandlesAfterDiscovery() {
        val index = Lookup(listOf(directory))
        val threads = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val entries = List(8) { i ->
                threads.submit<TypeEntry?> {
                    start.await()
                    if (i % 2 == 0) index.entry(Aa::class) else index.all.types[Aa::class]
                }
            }
            start.countDown()
            val a = assertNotNull(entries.first().get())
            for (entry in entries) assertSame(a, entry.get())
        } finally {
            threads.shutdownNow()
        }
    }

    @Test fun plainContributorsRemainUsable() {
        val index = Lookup(listOf(directory.provider(0)))
        assertSame(index.entry(Aa::class), index.all.types.getValue(Aa::class))
        assertEquals(listOf(0), reads)
    }
}
