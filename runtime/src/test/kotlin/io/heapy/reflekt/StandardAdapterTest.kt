package io.heapy.reflekt

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.runtime.*
import kotlin.reflect.*
import kotlin.test.*

/** Exercises the public adapter with an empty index and no runtime reflection dependency. */
class StandardAdapterTest {
    @Test fun stdlibOperationsWorkWithoutAFallback() {
        assertTrue(indexedIsSubclassOf(Int::class, Number::class))
        assertTrue(indexedIsSuperclassOf(Any::class, String::class))
        assertEquals(2, checkedCast(Int::class, 2))
        assertNull(indexedSafeCast(Int::class, "2"))
        assertFailsWith<TypeCastException> { checkedCast(String::class, 2) }
        val projection = KTypeProjection.covariant(typeOf<String>())
        val type = indexedCreateType(List::class, listOf(projection), nullable = true)
        assertTrue(type.isMarkedNullable)
        assertEquals(projection, type.arguments.single())
        assertTrue(indexedIsSubtypeOf(typeOf<List<Int>>(), typeOf<List<Number>>()))
        assertFalse(indexedIsSupertypeOf(typeOf<List<Int>>(), typeOf<List<Number>>()))
    }

    @Test fun missingMetadataReportsHowToEnableTheProvider() {
        val missing = assertFailsWith<UnsupportedOperationException> {
            indexedClassValue(String::class, ClassOperation.MEMBERS)
        }
        assertContains(missing.message!!, "fallback.set(true)")
    }
}
