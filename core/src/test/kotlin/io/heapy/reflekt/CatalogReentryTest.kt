package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import kotlin.reflect.KClass
import kotlin.test.*

class CatalogReentryTest {
    private enum class Operation { HASH, EQUALS }
    private class Subject
    private class Neighbor

    private class Key<T : Any>(
        private val source: KClass<T>, private val observe: (Operation) -> Unit = {},
    ) : KClass<T> by source {
        override fun hashCode(): Int {
            observe(Operation.HASH)
            return 17 // All keys share one bucket, even after a resize.
        }

        override fun equals(other: Any?): Boolean {
            observe(Operation.EQUALS)
            return other is Key<*> && source == other.source
        }
    }

    private fun register(sink: IndexSink, trigger: Operation): List<KClass<*>> {
        val neighbor = Key(Neighbor::class)
        val nested = listOf(
            String::class, Double::class, Int::class, Long::class, Boolean::class, Char::class,
            Short::class, Byte::class, Float::class, List::class, Set::class, Map::class,
        ).map { Key(it) }
        var entered = false
        val key = Key(Subject::class) { operation ->
            if (operation == trigger && !entered) {
                entered = true
                // Grow and rebalance the bucket during an outer insertion.
                for (other in nested) sink.addType(other, "", "", null, 0, null) {}
            }
        }
        sink.addType(neighbor, "", "", null, 0, null) {}
        sink.addType(key, "", "", null, 0, null) {}
        assertTrue(entered)
        assertTrue(key == Key(Subject::class) && Key(Subject::class) == key)
        assertTrue(key != neighbor && neighbor != key)
        return listOf(key, neighbor) + nested
    }

    @Test fun hashingAKeyCannotHideItFromTheFile() = checkFile(Operation.HASH)
    @Test fun comparingKeysCannotHideOneFromTheFile() = checkFile(Operation.EQUALS)
    @Test fun hashingAKeyCannotHideItFromTheCatalog() = checkCatalog(Operation.HASH)
    @Test fun comparingKeysCannotHideOneFromTheCatalog() = checkCatalog(Operation.EQUALS)

    @Test fun aHandledHashFailureLeavesTheSinkReadyForTheNextRegistration() {
        val failure = IllegalStateException("broken type")
        val broken = Key(Subject::class) { throw failure }
        val catalog = Catalog {
            assertSame(failure, assertFailsWith<IllegalStateException> {
                addType(broken, "", "", null, 0, null) {}
            })
            addType(Neighbor::class, "", "", null, 0, null) {}
        }
        assertEquals(setOf<KClass<*>>(Neighbor::class), catalog.types.keys)
    }

    @Test fun failedNameResolutionCannotPublishHalfAnEntry() {
        val failure = IllegalStateException("no name")
        val neighbor = Neighbor::class
        val key = object : KClass<Subject> by Subject::class {
            override val qualifiedName: String get() = throw failure
            override fun hashCode() = 71
            override fun equals(other: Any?) = this === other
        }
        val catalog = Catalog {
            assertSame(failure, assertFailsWith<IllegalStateException> {
                addType(key, "", "", null, 0, null) {}
            })
            addType(neighbor, "", "", null, 0, null) {}
        }
        assertEquals(setOf<KClass<*>>(Neighbor::class), catalog.types.keys)
        assertSame(neighbor, catalog.names[neighbor.qualifiedName])
    }

    private fun checkFile(trigger: Operation) {
        lateinit var keys: List<KClass<*>>
        val provider = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                keys = register(sink, trigger)
            }
        }
        val directory = object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun provider(index: Int) = provider
            override fun file(name: String) = 0
        }
        val index = Lookup(listOf(directory))
        val partial = index.find(Subject::class.qualifiedName!!)
        val entries = keys.map(index::entry)
        val all = index.all
        assertEquals(keys.size, all.types.size)
        assertSame<KClass<*>?>(keys.first(), index.find(Subject::class.qualifiedName!!))
        assertSame<KClass<*>?>(keys.first(), partial, "File and aggregate disagree on the name")
        keys.forEachIndexed { i, key -> assertSame(all.types.getValue(key), entries[i]) }
    }

    private fun checkCatalog(trigger: Operation) {
        lateinit var keys: List<KClass<*>>
        val catalog = Catalog { keys = register(this, trigger) }
        assertEquals(keys.size, catalog.types.size)
        for (key in keys) {
            assertTrue(catalog.types.keys.any { it === key })
            assertSame<KClass<*>?>(key, catalog.names[key.qualifiedName!!])
            assertNotNull(catalog.types[key], "An iterated key is missing from its own map")
        }
    }
}
