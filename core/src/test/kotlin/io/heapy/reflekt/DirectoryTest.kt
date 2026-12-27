package io.heapy.reflekt

import io.heapy.reflekt.model.*
import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektDirectory
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.TypeEntry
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
                sink.addType(models[index], "", "", null, CLASS_CONCRETE, null) {}
            }
        }
    }

    private val old = object : ReflektIndex {
        override fun formatVersion() = -1
        override fun register(sink: IndexSink) = error("Must not register an incompatible index")
    }

    @Test fun incompatibleProvidersFailBeforeRegistration() {
        val failure = assertFailsWith<IllegalArgumentException> { Lookup(listOf(old)) }
        assertContains(failure.message!!, "found -1")
    }

    @Test fun currentDirectoryCannotHideAnIncompatibleProvider() {
        val wrapper = object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String) = if (name == Aa::class.qualifiedName) 0 else -1
            override fun provider(index: Int) = old
        }
        val linked = Lookup(listOf(wrapper))
        val mixed = Lookup(listOf(wrapper, directory.provider(0)))
        for (index in listOf(linked, mixed)) {
            val failure = assertFailsWith<IllegalArgumentException> { index.entry(Aa::class) }
            assertContains(failure.message!!, "found -1")
        }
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
        assertPublicationUnlocked()
        val threads = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val entries = List(8) { i ->
                threads.submit<TypeEntry?> {
                    start.await()
                    checkedPublication {
                        if (i % 2 == 0) index.entry(Aa::class) else index.all.types[Aa::class]
                    }
                }
            }
            start.countDown()
            val a = assertNotNull(entries.first().awaitPublication(10))
            for (entry in entries) assertSame(a, entry.awaitPublication(10))
        } finally {
            threads.shutdownNow()
        }
    }

    @Test fun plainContributorsRemainUsable() {
        val index = Lookup(listOf(directory.provider(0)))
        assertSame(index.entry(Aa::class), index.all.types.getValue(Aa::class))
        assertEquals(listOf(0), reads)
    }

    @Test fun anUnknownNameDoesNotAcquireThePublicationMonitor() {
        lateinit var index: Lookup
        val directory = object : ReflektDirectory(0) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String): Int {
                assertFalse(Thread.holdsLock(index))
                return -1
            }
            override fun provider(index: Int): ReflektIndex = error("No matching provider")
        }
        index = Lookup(listOf(directory))
        assertNull(index.entry(String::class))
        assertNull(index.find("does.not.Exist"))
    }

    @Test fun aRetainedSinkCannotMutateAPublishedCatalog() {
        lateinit var captured: IndexSink
        val provider = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                captured = sink
                sink.addType(Aa::class, "tag", "", null, 0, null) {}
            }
        }
        val catalog = Lookup(listOf(provider)).all
        captured.addType(BB::class, "tag", "", null, 0, null) {}
        assertEquals(setOf<kotlin.reflect.KClass<*>>(Aa::class), catalog.types.keys.toSet())
        assertEquals(listOf("tag"), catalog.types.getValue(Aa::class).annotations)
        assertFails { (catalog.types as MutableMap<*, *>).clear() }
        assertFails { (catalog.types.getValue(Aa::class).annotations as MutableList<*>).clear() }
    }

    @Test fun loadingAnAdjacentNameDoesNotShadowALaterProvider() {
        fun file(types: List<kotlin.reflect.KClass<*>>, bits: Int) = object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String) = if (types.any { it.qualifiedName == name }) 0 else -1
            override fun provider(index: Int) = object : ReflektIndex {
                override fun formatVersion() = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    for (type in types) sink.addType(type, "", "", null, bits, null) {}
                }
            }
        }
        val index = Lookup(listOf(file(models, 0), file(listOf(BB::class), CLASS_FINAL)))
        assertNotNull(index.entry(Aa::class))
        val winner = assertNotNull(index.entry(BB::class))
        assertTrue(winner.has(CLASS_FINAL))
        assertSame(winner, index.all.types[BB::class])
        assertEquals(models, index.all.types.keys.toList())
    }
}
