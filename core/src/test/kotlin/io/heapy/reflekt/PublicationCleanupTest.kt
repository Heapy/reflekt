package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.activeHeader
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.typeOf
import kotlin.test.*

class PublicationCleanupTest {
    private open class Base
    private class Child : Base()

    // A long-lived worker must release the whole recursion table, including its high-water capacity.
    private fun local(owner: String, name: String): ThreadLocal<*> {
        val field = Class.forName(owner).getDeclaredField(name)
        check(field.trySetAccessible())
        return assertIs<ThreadLocal<*>>(field.get(null))
    }

    private fun ThreadLocal<*>.assertReleased() {
        try {
            assertNull(get())
        } finally {
            // Even get() on an empty ThreadLocal installs a null entry.
            remove()
        }
    }

    @Test fun failedAndSuccessfulNameScansReleaseTheRecursionTable() {
        val names = local(PUBLICATION_CLASS, "names")
        val failure = IllegalStateException("name unavailable")
        var fail = true
        val key = object : FunctionReferenceImpl(0, javaClass, "item", "item()I", 0) {
            override fun hashCode() = 1
            override val name: String get() {
                if (fail) throw failure
                return "item"
            }
        }
        val entry = TypeEntry(Child::class, emptyList(), emptyList(), null, 0, null) {
            it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            it.addPlain(key, FUNCTION_PUBLIC, typeOf<Int>(), null, null) { 42 }
        }
        entry.details
        assertSame(failure, assertFails { entry.unique("item") })
        names.assertReleased()
        fail = false
        assertEquals(42, assertNotNull(entry.unique("item")).call())
        names.assertReleased()
    }

    @Test fun failingAnInnerLinkRetainsOnlyTheOuterHeaderUntilPublication() {
        val pending = local("io.heapy.reflekt.index.TypeEntryKt", "pending")
        val outer = linkingClass(CLASS_LINK_MEMBERS)
        val inner = linkingClass(CLASS_LINK_MEMBERS)
        val failure = LinkageError("parent")
        fun builder() = MetadataBuilder().apply { supertypes(listOf(typeOf<Base>())) }
        builder().buildFor(Child::class, outer) {
            val header = assertNotNull(outer.activeHeader())
            assertSame(failure, assertFails {
                builder().buildFor(Child::class, inner) {
                    assertNotNull(inner.activeHeader())
                    assertSame(header, outer.activeHeader())
                    throw failure
                }
            })
            assertSame(header, outer.activeHeader())
            assertEquals(setOf(outer), assertIs<Map<*, *>>(pending.get()).keys)
            null
        }
        pending.assertReleased()
        assertSame(failure, assertFails { builder().buildFor(Child::class, outer) { throw failure } })
        pending.assertReleased()
    }
}
