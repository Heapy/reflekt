package io.heapy.reflekt

import io.heapy.reflekt.index.Catalog
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.invocation.SharedFunction
import io.heapy.reflekt.invocation.sharedFunctionReference
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.typeOf
import kotlin.test.*

private fun typedSample() = "value"

class MetadataRegistrationTest {
    private data class Item(val id: Int)

    @Test fun modifierQueriesRejectOtherOperationsWithoutLoadingMembers() {
        val entry = TypeEntry(Item::class, emptyList(), emptyList(), null, CLASS_FINAL, null) { error("eager") }
        assertTrue(entry.has(ClassOperation.IS_FINAL))
        assertFalse(entry.has(ClassOperation.IS_OPEN))
        assertFailsWith<IllegalArgumentException> { entry.has(ClassOperation.MEMBERS) }
    }

    @Test fun typedDiscoveryDoesNotImplyACompleteFileFacade() {
        val signature = typeOf<() -> String>()
        val entry = Catalog {
            addFunction(::typedSample, "First\r\n\nSecond\r", signature, { error("eager") }, true, false)
        }.functions.single()
        assertFalse(entry.completeFacade)
        assertNull(entry.facade)
        assertEquals(signature, entry.signature)
        assertEquals(listOf("First", "Second"), entry.annotations)
    }

    @Test fun inheritedContributorsRequireAnActiveCallable() {
        val builder = MetadataBuilder()
        assertFailsWith<IllegalStateException> { builder.inheritedFrom(0) }
        builder.addPlain(::typedSample, 0, typeOf<String>(), null, null) { typedSample() }
        builder.inheritedFrom(1, 3)
        builder.finishCallable()
        assertFailsWith<IllegalStateException> { builder.inheritedFrom(2) }
        assertContentEquals(intArrayOf(1, 3), builder.contributors?.get(::typedSample))
    }

    @Test fun publishingASeparateConstructorTableLinksItsHandleWithoutReadingMembers() {
        val key = sharedFunctionReference(Item::class, "<init>", "<init>(I)V", 1) as SharedFunction
        val entry = TypeEntry(Item::class, emptyList(), emptyList(), null, CLASS_FINAL, { builder ->
            builder.addPlain(key, FUNCTION_CONSTRUCTOR, typeOf<Item>(), typeOf<Int>(), null) { Item(it[0] as Int) }
            builder.plainParameter("id", PARAMETER_VALUE)
        }) { error("eager") }
        assertNull(key.canonical)
        val table = entry.constructorDetails
        assertSame(table.functions.getValue(key), key.canonical)
        assertEquals(Item(42), key(42))
        assertSame(table, entry.constructorDetails)
    }
}
