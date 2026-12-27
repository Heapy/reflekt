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

    class Outer<T> {
        inner class Inner<U>
        class Nested<V>
    }

    @Test fun validateTypeArgumentsWithoutAnIndexOrFull() {
        for ((target, arity) in listOf(
            IntArray::class to 0, Array<String>::class to 1, Array<IntArray>::class to 1,
            List::class to 1, Map.Entry::class to 2, Outer.Inner::class to 2, Outer.Nested::class to 1,
        )) {
            for (count in 0..3) {
                val arguments = List(count) { KTypeProjection.STAR }
                if (arity == count) assertEquals(arguments, indexedCreateType(target, arguments).arguments)
                else assertFailsWith<IllegalArgumentException> { indexedCreateType(target, arguments) }
            }
        }
        assertFalse(indexedIsSubclassOf(Array<String>::class, Array<Any>::class))
        assertTrue(indexedIsSubclassOf(Array<String>::class, Cloneable::class))
        assertTrue(indexedIsSuperclassOf(Array<String>::class, Array<String>::class))
    }

    @Test fun missingMetadataReportsHowToEnableTheProvider() {
        val missing = assertFailsWith<UnsupportedOperationException> {
            indexedClassValue(String::class, ClassOperation.MEMBERS)
        }
        assertContains(missing.message!!, "fallback.set(true)")
    }
}
