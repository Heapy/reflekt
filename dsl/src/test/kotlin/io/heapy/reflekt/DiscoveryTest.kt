package io.heapy.reflekt

import UnnamedPackageFixture
import io.heapy.reflekt.index.IndexSink
import kotlin.reflect.KClass
import kotlin.test.*

class DiscoveryTest {
    private class Model
    private class Plain

    @Test fun indexedPackagesFollowJvmClassRules() {
        val types = listOf(Plain::class, Array<Array<Model>>::class, IntArray::class, Int::class, UnnamedPackageFixture::class)
        for (type in types) {
            val index = Discovery(CatalogFixture.catalog {
                it.addType(type, "", "kotlin.Any", null, 0, null) {}
            })
            val expected = type.java.packageName
            assertEquals(listOf(type), index.packages[expected], type.java.name)
            assertTrue(type.isInPackage(expected))
            assertFalse(type.isInPackage("$expected.nested"))
            if (expected.isNotEmpty()) assertFalse(type.isInPackage(expected.dropLast(1)))
        }
    }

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
