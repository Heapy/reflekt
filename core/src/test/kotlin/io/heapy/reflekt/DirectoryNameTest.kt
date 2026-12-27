package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.KClass
import kotlin.test.*

private class DirectoryTopLevel

class DirectoryNameTest {
    private class Nested

    private fun directory(type: KClass<*>, expected: String?): Lookup {
        val provider = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) = sink.addType(type, "", "", null, 0, null) {}
        }
        return Lookup(listOf(object : ReflektDirectory(1) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String): Int {
                assertEquals(expected, name)
                return 0
            }
            override fun provider(index: Int) = provider
        }))
    }

    @Test fun directoryKeysUseKotlinNamesAcrossBothLookupOrders() {
        class Local
        val anonymous = object {}
        val classes = listOf(
            DirectoryTopLevel::class, Nested::class, Local::class, anonymous::class,
            Int::class, Int::class.javaObjectType.kotlin, IntArray::class, Array<Nested>::class,
            Void.TYPE.kotlin, Runnable {}.javaClass.kotlin,
            String::class, List::class, Map.Entry::class, Function1::class,
            java.util.concurrent.TimeUnit::class, java.util.AbstractMap.SimpleEntry::class,
        )
        for (type in classes) {
            val name = type.qualifiedName
            if (name == null) {
                assertNull(directory(type, null).entry(type))
                continue
            }
            for (byNameFirst in listOf(false, true)) {
                val index = directory(type, name)
                if (byNameFirst) assertSame(type, index.find(name))
                val entry = assertNotNull(index.entry(type))
                assertSame(type, entry.type)
                assertSame(type, index.find(name))
                assertSame(entry, index.all.types.getValue(type))
                assertSame(type, index.find(name))
            }
        }
    }

    @Test fun customMirrorsOwnTheirNamesEvenIfTheyExposeAJavaClass() {
        var reads = 0
        val mirror = object : KClass<Nested> by Nested::class, ClassBasedDeclarationContainer {
            override fun equals(other: Any?) = this === other
            override fun hashCode() = System.identityHashCode(this)
            override val jClass: Class<*> get() = error("A custom mirror controls its own name")
            override val qualifiedName: String get() {
                reads++
                return "synthetic.Name"
            }
        }
        val index = directory(mirror, "synthetic.Name")
        val entry = assertNotNull(index.entry(mirror))
        assertEquals(2, reads)
        assertSame(mirror, index.find("synthetic.Name"))
        assertSame(entry, index.all.types.getValue(mirror))
        assertEquals(3, reads)
    }
}
