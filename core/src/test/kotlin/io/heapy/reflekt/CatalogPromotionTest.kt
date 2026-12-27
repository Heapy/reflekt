package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektDirectory
import io.heapy.reflekt.index.ReflektIndex
import kotlin.reflect.KClass
import kotlin.test.*

class CatalogPromotionTest {
    private class First
    private class Second
    private class Nested

    @Test fun promotionRetainsTypesRegisteredWhileReadingTheFirstClassName() {
        var nested = 0
        val provider = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                val wrapped = object : KClass<First> by First::class {
                    override fun equals(other: Any?) = this === other
                    override fun hashCode() = System.identityHashCode(this)
                    override val qualifiedName: String? get() {
                        if (nested == 0) {
                            nested++
                            sink.addType(Nested::class, "", "", null, 0, null) {}
                        }
                        return First::class.qualifiedName
                    }
                }
                sink.addType(wrapped, "", "", null, 0, null) {}
                sink.addType(Second::class, "", "", null, 0, null) {}
            }
        }
        val directory = object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun provider(index: Int) = provider
            override fun file(name: String) = 0
        }
        val index = Lookup(listOf(directory))
        val entry = index.entry(Nested::class)
        assertEquals(1, nested)
        assertNotNull(entry, "file promotion discarded a nested registration")
        assertSame(entry, index.all.types.getValue(Nested::class))
        assertEquals(
            listOf(First::class.qualifiedName, Nested::class.qualifiedName, Second::class.qualifiedName),
            index.all.types.keys.map { it.qualifiedName },
        )
    }
}
