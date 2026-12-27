package io.heapy.reflekt

import io.heapy.reflekt.index.IndexSink
import kotlin.reflect.KClass
import kotlin.test.*

class DiscoveryTest {
    private class Model
    private class Plain

    @Test fun publishedSubtypesPreserveOrderAndRejectWrites() {
        lateinit var retained: IndexSink
        val index = Discovery(CatalogFixture.catalog {
            retained = it
            it.addType(Model::class, "tag\ntag", "kotlin.Any", null, 0, null) {}
            it.addType(Plain::class, "tag", "kotlin.Any", null, 0, null) {}
        })
        retained.addType(String::class, "tag", "kotlin.Any", null, 0, null) {}
        val expected = listOf<KClass<*>>(Model::class, Plain::class)
        val subtypes = index.subtypes[Any::class]
        assertFailsWith<UnsupportedOperationException> { (subtypes as MutableList).clear() }
        assertEquals(expected, index.subtypes[Any::class].map { it.type })
        assertEquals(expected, index.packages.getValue(Plain::class.java.packageName))
        assertEquals(expected, index.annotated.getValue("tag"))
        assertFailsWith<UnsupportedOperationException> { (index.annotated["tag"] as MutableList<*>).clear() }
        assertFailsWith<UnsupportedOperationException> { (index.packages as MutableMap<*, *>).clear() }
        assertSame(index.subtypes, index.subtypes)
    }
}
