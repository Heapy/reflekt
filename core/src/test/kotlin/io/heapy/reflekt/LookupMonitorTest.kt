package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektDirectory
import io.heapy.reflekt.index.ReflektIndex
import kotlin.reflect.KClass
import kotlin.test.*

class LookupMonitorTest {
    private class Subject

    @Test fun aPublishedNameComparesTypesOutsideTheLookupMonitor() = publishDuringSelection(complete = false)

    @Test fun aPublishedCatalogHashesTypesOutsideTheLookupMonitor() = publishDuringSelection(complete = true)

    private fun publishDuringSelection(complete: Boolean) {
        lateinit var index: Lookup
        val name = Subject::class.qualifiedName!!
        val type = object : KClass<Subject> by Subject::class {
            override fun equals(other: Any?): Boolean {
                assertFalse(Thread.holdsLock(index), "Lookup held its monitor during KClass.equals")
                return this === other
            }

            override fun hashCode(): Int {
                assertFalse(Thread.holdsLock(index), "Lookup held its monitor during KClass.hashCode")
                return System.identityHashCode(this)
            }
        }
        var scans = 0
        var registrations = 0
        val provider = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                registrations++
                sink.addType(type, "", "", null, 0, null) {}
            }
        }
        val directory = object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun provider(index: Int) = provider
            override fun file(name: String): Int {
                // Force the same publication window as a competing reader without a scheduler dependency.
                if (++scans == 1) {
                    if (complete) index.all else assertSame<KClass<*>?>(type, index.find(name))
                }
                return 0
            }
        }
        index = Lookup(listOf(directory))
        val entry = assertNotNull(index.entry(type))
        assertSame(entry, index.all.types.getValue(type))
        assertSame<KClass<*>?>(type, index.find(name))
        assertEquals(1, registrations)
    }
}
