package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import kotlin.reflect.KClass
import kotlin.test.*

private class DirectoryModel

class DirectoryIdentityTest {
    private val name = DirectoryModel::class.qualifiedName!!

    private fun directory(
        type: KClass<*>?, label: String, select: () -> Unit = {}, before: IndexSink.() -> Unit = {}, after: () -> Unit = {},
    ) = object : ReflektDirectory(1) {
        override fun formatVersion() = IndexFormat.VERSION
        override fun file(name: String): Int {
            if (name != this@DirectoryIdentityTest.name) return -1
            select()
            return 0
        }
        override fun provider(index: Int) = object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.before()
                if (type != null) sink.addType(type, label, "", null, 0, null) {}
                after()
            }
        }
    }

    @Test fun skippedOptionalDeclarationDoesNotHideAnEarlierProvider() {
        for (byNameFirst in listOf(true, false)) {
            val reads = mutableListOf<String>()
            val index = Lookup(listOf(
                directory(DirectoryModel::class, "present") { reads += "present" },
                directory(null, "unavailable") { reads += "skipped" },
            ))
            if (byNameFirst) assertEquals(DirectoryModel::class, index.find(name))
            val entry = assertNotNull(index.entry(DirectoryModel::class))
            assertEquals(DirectoryModel::class, index.find(name))
            assertSame(entry, index.all.types.getValue(DirectoryModel::class))
            assertSame(entry, index.entry(DirectoryModel::class))
            assertEquals(DirectoryModel::class, index.find(name))
            assertEquals(listOf("skipped", "present"), reads)
        }
    }

    @Test fun failedNewerProviderMustRetryBeforeAnOlderDeclarationCanBeChosen() {
        for (byNameFirst in listOf(true, false)) {
            val failure = LinkageError("incomplete registration")
            var oldReads = 0
            var attempts = 0
            val index = Lookup(listOf(
                directory(DirectoryModel::class, "old") { oldReads++ },
                directory(DirectoryModel::class, "new") { if (++attempts == 1) throw failure },
            ))
            assertSame(failure, assertFailsWith<LinkageError> {
                if (byNameFirst) index.find(name) else index.entry(DirectoryModel::class)
            })
            assertEquals(DirectoryModel::class, index.find(name))
            val winner = assertNotNull(index.entry(DirectoryModel::class))
            assertEquals(listOf("new"), winner.annotations)
            assertEquals(0, oldReads)
            assertSame(winner, index.all.types.getValue(DirectoryModel::class))
            assertEquals(1, oldReads)
            assertEquals(2, attempts)
        }
    }

    private fun childClass(): KClass<*> {
        val type = DirectoryModel::class.java
        return object : ClassLoader(type.classLoader) {
            fun copy(): Class<*> {
                val path = type.name.replace('.', '/') + ".class"
                val bytes = checkNotNull(parent.getResourceAsStream(path)).use { it.readBytes() }
                return defineClass(type.name, bytes, 0, bytes.size)
            }
        }.copy().kotlin
    }

    @Test fun typedLookupSelectsTheExactClassWithinAMultiTypeFile() {
        val child = childClass()
        val parent = DirectoryModel::class
        val index = Lookup(listOf(directory(child, "child", before = {
            addType(parent, "parent", "", null, 0, null) {}
        })))
        val old = assertNotNull(index.entry(parent))
        assertEquals(child, index.find(name))
        val current = assertNotNull(index.entry(child))
        assertSame(index.all.types[parent], old)
        assertSame(index.all.types[child], current)
        assertEquals(child, index.find(name))
    }

    @Test fun repeatedRegistrationWithinAFileKeepsTheLastNameWinner() {
        val child = childClass()
        val parent = DirectoryModel::class
        val index = Lookup(listOf(directory(parent, "updated", before = {
            addType(parent, "original", "", null, 0, null) {}
            addType(child, "child", "", null, 0, null) {}
        })))
        assertEquals(parent, index.find(name))
        val updated = assertNotNull(index.entry(parent))
        assertEquals(listOf("updated"), updated.annotations)
        assertSame(index.all.types[parent], updated)
        assertEquals(parent, index.find(name))
        assertEquals(listOf(parent, child), index.all.types.keys.toList())
    }

    @Test fun equalQualifiedNamesFromDifferentLoadersPreserveTypedLookupsAcrossDiscovery() {
        val childType = childClass()
        assertEquals(name, childType.qualifiedName)
        assertNotEquals<KClass<*>>(DirectoryModel::class, childType)
        for (byNameFirst in listOf(true, false)) {
            val index = Lookup(listOf(directory(DirectoryModel::class, "parent"), directory(childType, "child")))
            if (byNameFirst) assertEquals(childType, index.find(name))
            val parent = index.entry(DirectoryModel::class)
            assertEquals(childType, index.find(name), "A typed parent lookup must not overwrite the name winner")
            val child = index.entry(childType)
            assertEquals(childType, index.find(name))
            assertSame(index.all.types.getValue(DirectoryModel::class), parent)
            assertSame(index.all.types.getValue(childType), child)
            assertEquals(childType, index.find(name))
        }

        lateinit var index: Lookup
        index = Lookup(listOf(
            directory(DirectoryModel::class, "parent"),
            directory(childType, "child", select = { index.all }),
        ))
        val parent = index.entry(DirectoryModel::class)
        assertSame(index.all.types.getValue(DirectoryModel::class), parent)
        assertEquals(childType, index.find(name))
    }
}
