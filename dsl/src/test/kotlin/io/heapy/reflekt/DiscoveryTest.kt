package io.heapy.reflekt

import UnnamedPackageFixture
import io.heapy.reflekt.index.IndexSink
import kotlin.reflect.KClass
import kotlin.reflect.typeOf
import kotlin.test.*

private fun completeOnly() = 0
private fun typedOnly() = 1
private fun bothViews() = 2
private fun neitherView() = 3

class DiscoveryTest {
    @Test fun functionDiscoveryPreservesRegistrationOrderAndSkipsUntypedSignatures() {
        val signature = typeOf<() -> Int>()
        val rows = listOf(::completeOnly, ::typedOnly, ::bothViews, ::neitherView, ::bothViews)
        val catalog = CatalogFixture.catalog { sink ->
            for ((i, fn) in rows.withIndex()) {
                sink.addFunction(fn, "tag$i", signature, { error("eager details") },
                    typed = i in listOf(1, 2, 4), completeFacade = i in listOf(0, 2, 4))
            }
        }
        val index = Discovery(catalog)
        val declarations = index.declarations
        val typed = index.functions
        assertEquals(rows, declarations)
        rows.forEachIndexed { i, fn -> assertSame(fn, declarations[i]) }
        assertEquals(listOf(1, 2, 4).map(rows::get), typed.map { it.function })
        assertEquals(listOf("tag1", "tag2", "tag4"), typed.flatMap { it.annotations })
        assertTrue(typed.all { it.signature == signature })
        assertFailsWith<UnsupportedOperationException> { (declarations as MutableList<*>).clear() }
        assertFailsWith<UnsupportedOperationException> { (typed as MutableList<*>).clear() }
        assertSame(declarations, index.declarations)
        assertSame(typed, index.functions)
    }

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
