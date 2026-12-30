package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlin.test.*

class DynamicDirectoryTest {
    private class Subject
    private val type = Subject::class
    private val name = type.qualifiedName!!

    private open inner class Mirror : KClass<Subject> by type {
        override fun equals(other: Any?) = this === other
        override fun hashCode() = System.identityHashCode(this)
    }

    private inner class ReentrantMirror : Mirror() {
        var onCopy: (() -> Unit)? = null
        override fun hashCode(): Int {
            val action = onCopy
            onCopy = null
            action?.invoke()
            return super.hashCode()
        }
    }

    private inner class Directory(
        val classes: List<KClass<*>> = listOf(type, type),
        val register: (Int) -> Unit = {},
    ) : ReflektDirectory(classes.size) {
        @Volatile var position = 0

        override fun formatVersion() = IndexFormat.VERSION
        override fun file(name: String) = if (name == this@DynamicDirectoryTest.name) position else -1
        override fun provider(index: Int) = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                this@Directory.register(index)
                sink.addType(classes[index], "file$index", "", { index }, 0, null) {}
            }
        }
    }

    @Test fun aPublishedEntrySurvivesALaterMappingAndCatalogDiscovery() {
        val directory = Directory()
        val index = Lookup(listOf(directory))
        directory.position = -1
        assertNull(index.entry(type))
        directory.position = 0
        val first = assertNotNull(index.entry(type))
        directory.position = 1
        assertSame(first, index.entry(type))
        assertSame(first, index.all.types.getValue(type))
        assertSame(first, index.entry(type))
        assertEquals(listOf("file0"), first.annotations)
        assertEquals(0, first.instance?.invoke())
    }

    @Test fun aShadowedClassKeepsItsOwnEntryWithoutChangingTheNameWinner() {
        val other = Mirror()
        val directory = Directory(listOf(type, other, other))
        val index = Lookup(listOf(directory))
        val first = assertNotNull(index.entry(type))
        assertNull(index.entry(other))
        directory.position = 1
        val second = assertNotNull(index.entry(other))
        assertEquals(1, second.instance?.invoke())
        directory.position = 2
        assertSame(second, index.entry(other))
        assertSame(type, index.find(name))
        val catalog = index.all
        assertSame(first, catalog.types.getValue(type))
        assertSame(second, catalog.types.getValue(other))
        assertSame(type, index.find(name))
    }

    @Test fun aSlowerFileMustReturnTheAlreadyPublishedEntry() {
        val opened = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val directory = Directory { file ->
            if (file == 0) {
                opened.countDown()
                assertTrue(resume.await(10, TimeUnit.SECONDS))
            }
        }
        val index = Lookup(listOf(directory))
        val worker = Executors.newSingleThreadExecutor()
        try {
            val slow = worker.submit<TypeEntry?> { index.entry(type) }
            assertTrue(opened.await(10, TimeUnit.SECONDS))
            directory.position = 1
            val fast = assertNotNull(index.entry(type))
            resume.countDown()
            assertSame(fast, slow.awaitPublication(10))
            assertEquals(listOf("file1"), fast.annotations)
            assertSame(fast, index.all.types.getValue(type))
        } finally {
            resume.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun copyingShadowedKeysCanPublishTheSameOrAnotherClass() {
        for (same in listOf(true, false)) {
            val witness = ReentrantMirror()
            val requested = Mirror()
            val nested = if (same) requested else Mirror()
            val directory = Directory(listOf(type, witness, requested, nested))
            val index = Lookup(listOf(directory))
            val original = assertNotNull(index.entry(type))
            directory.position = 1
            val previous = assertNotNull(index.entry(witness))
            var winner: TypeEntry? = null
            witness.onCopy = {
                directory.position = 3
                winner = index.entry(nested)
            }
            directory.position = 2
            val result = assertNotNull(index.entry(requested))
            assertEquals(3, assertNotNull(winner).instance?.invoke())
            assertEquals(if (same) 3 else 2, result.instance?.invoke())
            directory.position = -1
            assertSame(winner, index.entry(nested))
            assertSame(previous, index.entry(witness))
            assertSame(original, index.entry(type))
            assertSame(type, index.find(name))
            assertSame(result, index.all.types[requested])
            assertSame(winner, index.all.types[nested])
        }
    }

    @Test fun discoveryDuringNameLookupRetainsAnAlreadyPublishedShadowedEntry() {
        lateinit var index: Lookup
        val key = object : Mirror() {
            var discover = false

            override val qualifiedName: String
                get() {
                    if (discover) {
                        discover = false
                        index.all
                    }
                    return this@DynamicDirectoryTest.name
                }
        }
        val directory = Directory(listOf(type, key))
        index = Lookup(listOf(directory))
        val primary = assertNotNull(index.entry(type))
        directory.position = 1
        val shadowed = assertNotNull(index.entry(key))
        directory.position = -1
        assertSame(shadowed, index.entry(key))
        key.discover = true
        assertSame(shadowed, index.entry(key))
        assertSame(shadowed, index.all.types[key])
        assertSame(primary, index.entry(type))
    }

    @Test fun discoveryDuringACopySupersedesThePendingShadowedEntry() {
        val witness = ReentrantMirror()
        val requested = Mirror()
        val directory = Directory(listOf(type, witness, requested, requested))
        val index = Lookup(listOf(directory))
        val original = assertNotNull(index.entry(type))
        directory.position = 1
        val previous = assertNotNull(index.entry(witness))
        witness.onCopy = { index.all }
        directory.position = 2
        val result = assertNotNull(index.entry(requested))
        assertEquals(3, result.instance?.invoke())
        assertSame(result, index.all.types[requested])
        assertSame(previous, index.all.types[witness])
        assertSame(original, index.all.types[type])
        assertSame(type, index.find(name))
    }

    @Test fun aLookupStartingBeforeDiscoveryUsesTheFrozenMappingWhenItReturns() {
        lateinit var index: Lookup
        val key = object : Mirror() {
            var reads = 0

            override val qualifiedName: String
                get() {
                    if (++reads == 2) index.all
                    return this@DynamicDirectoryTest.name
                }
        }
        index = Lookup(listOf(Directory(listOf(key, key))))
        val entry = assertNotNull(index.entry(key))
        assertSame(index.all.types.getValue(key), entry)
        assertEquals(listOf("file1"), entry.annotations)
    }
}
