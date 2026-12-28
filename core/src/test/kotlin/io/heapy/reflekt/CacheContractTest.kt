package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.buildMetadata
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.typeOf
import kotlin.test.*

internal fun ClassCache<*>.weakEntries(): Map<*, *>? =
    ClassCache::class.java.getDeclaredField("weak").also { check(it.trySetAccessible()) }.get(this) as Map<*, *>?

class CacheContractTest {
    // Measure retention without adding runtime diagnostics or depending on the garbage collector.
    private fun Any.read(field: String): Any? =
        javaClass.getDeclaredField(field).also { check(it.trySetAccessible()) }.get(this)

    private fun CallableCache.slots() = assertIs<AtomicReferenceArray<*>>(read("slots"))

    private fun handle(id: Int): GeneratedFunction {
        val reference = FunctionReferenceImpl(0, javaClass, "item$id", "item$id()I", 0)
        return buildMetadata {
            add(reference, typeOf<() -> Int>(), 0, emptyList()) { id }
        }.functions.getValue(reference)
    }

    @Test fun shortRunsRehashEveryHandleWithoutFillingTheReadersTable() {
        val cache = CallableCache()
        val original = cache.slots()
        val handles = List(4, ::handle)
        fun insert(entry: GeneratedFunction) {
            cache.remember(entry.reference as CallableReference, entry, CallableReference.NO_RECEIVER)
        }
        for (i in 0..1) {
            insert(handles[i])
            assertSame(handles[i], original[i])
            assertSame(handles[i], cache[handles[i].reference as CallableReference])
            assertNull(cache[handles[i + 1].reference as CallableReference])
        }
        insert(handles[2])
        val grown = cache.slots()
        assertNotSame(original, grown)
        // A concurrent reader can still be probing the old array for an absent key.
        assertTrue((0 until original.length()).any { original[it] == null })
        for (entry in handles.take(3)) assertSame(entry, cache[entry.reference as CallableReference])
        assertNull(cache[handles.last().reference as CallableReference])
    }

    @Test fun growthLeavesTheLastPublishedTableIntact() {
        val cache = CallableCache()
        val handles = List(65, ::handle)
        for ((i, entry) in handles.withIndex()) {
            val table = cache.slots()
            val full = i == table.length() / 2
            val before = if (full) List(table.length(), table::get) else null
            cache.remember(entry.reference as CallableReference, entry, CallableReference.NO_RECEIVER)
            if (before == null) continue
            assertNotSame(table, cache.slots())
            // A failed allocation must leave room for a miss even if another writer retries growth.
            before.forEachIndexed { index, value -> assertSame(value, table[index]) }
            for (known in handles.take(i + 1)) assertSame(known, cache[known.reference as CallableReference])
        }
    }

    @Test fun onlyNewCanonicalHandlesCountTowardsTableGrowth() {
        val cache = CallableCache()
        val initial = cache.slots()
        val handles = List(initial.length() / 2 + 1, ::handle)
        val first = handles.first()
        val reference = first.reference as CallableReference
        repeat(initial.length()) {
            cache.remember(reference, first, CallableReference.NO_RECEIVER)
            assertSame(initial, cache.slots())
            assertSame(first, cache[reference])
        }
        for (target in handles.drop(1).dropLast(1)) {
            cache.remember(target.reference as CallableReference, target, CallableReference.NO_RECEIVER)
            assertSame(initial, cache.slots())
        }
        val last = handles.last()
        cache.remember(last.reference as CallableReference, last, CallableReference.NO_RECEIVER)
        assertEquals(initial.length() * 2, cache.slots().length())
        for (target in handles) assertSame(target, cache[target.reference as CallableReference])
    }

    @Test fun foreignMissesAllocateNoTableAndLiveValuesAreWeaklyHeldAndReused() {
        var loads = 0
        val cache = object : ClassCache<Any?>() {
            override fun compute(type: Class<*>): Any? {
                assertFalse(Thread.holdsLock(this))
                loads++
                return if (type === String::class.java) Any() else null
            }
        }
        repeat(2) { assertNull(cache[Any::class.java]) }
        assertEquals(2, loads)
        assertNull(cache.weakEntries())
        val value = assertNotNull(cache[String::class.java])
        val table = assertNotNull(cache.weakEntries())
        repeat(3) { assertSame(value, cache[String::class.java]) }
        assertEquals(3, loads)
        assertNull(cache[Any::class.java])
        assertEquals(4, loads)
        assertEquals(setOf<Class<*>>(String::class.java), table.keys)
        val weak = assertIs<WeakReference<*>>(table.values.single())
        assertSame(value, weak.get())
        weak.clear()
        val replacement = assertNotNull(cache[String::class.java])
        assertNotSame(value, replacement)
        assertSame(replacement, cache[String::class.java])
        assertSame(replacement, assertIs<WeakReference<*>>(table.values.single()).get())
        assertEquals(5, loads)
    }

    @Test fun aOneTypeFileAllocatesTablesOnlyWhenASecondDeclarationArrives() {
        val file = CatalogBuilder()
        assertNull(file.find(String::class))
        file.addType(String::class, "", "", null, 0, null) {}
        val first = assertNotNull(file.find("kotlin.String"))
        assertSame(first, file.find(String::class))
        assertNull(file.find(Boolean::class))
        assertNull(file.read("many"))
        assertSame(first, file.read("single"))
        file.addType(Boolean::class, "", "", null, 0, null) {}
        assertNull(file.read("single"))
        assertSame(first, file.find("kotlin.String"))
        assertSame(first, file.find(String::class))
        assertSame(assertNotNull(file.find("kotlin.Boolean")), file.find(Boolean::class))
        assertNull(file.find(Int::class))
        file.close(false)
        assertNull(file.read("many"))
        assertNull(file.find("kotlin.String"))
        assertNull(file.find(String::class))
    }

    @Test fun fullDiscoveryDropsThePartialFileAndNameTablesWithoutReplacingHandles() {
        val name = String::class.qualifiedName!!
        val lookup = Lookup(listOf(object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String) = if (name == String::class.qualifiedName) 0 else -1
            override fun provider(index: Int) = object : ReflektIndex {
                override fun formatVersion() = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    sink.addType(String::class, "", "", null, 0, null) {}
                }
            }
        }))
        val partial = assertNotNull(lookup.entry(String::class))
        val files = assertIs<Map<*, *>>(lookup.read("files"))
        val names = assertIs<Map<*, *>>(lookup.read("names"))
        assertEquals(1, files.size)
        assertSame(partial, names[name])
        assertSame(partial, lookup.all.types.getValue(String::class))
        assertSame(partial, lookup.entry(String::class))
        assertTrue(files.isEmpty())
        assertTrue(names.isEmpty())
    }
}
