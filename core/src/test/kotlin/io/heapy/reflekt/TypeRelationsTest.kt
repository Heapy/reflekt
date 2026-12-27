package io.heapy.reflekt

import io.heapy.reflekt.types.resolveSubtype
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.test.*

class TypeRelationsTest {
    @Test fun invariantArgumentsRequireMutualSubtyping() {
        val star = typeOf<Array<List<*>>>()
        val any = typeOf<Array<List<Any?>>>()
        val strings = typeOf<Array<List<String>>>()
        assertEquals(true, resolveSubtype(star, any))
        assertEquals(true, resolveSubtype(any, star))
        assertEquals(false, resolveSubtype(strings, any))
        assertEquals(false, resolveSubtype(any, strings))
        val map = typeOf<MutableList<Map<String, *>>>()
        val expanded = typeOf<MutableList<Map<String, Any?>>>()
        assertEquals(true, resolveSubtype(map, expanded))
        assertEquals(true, resolveSubtype(expanded, map))
        assertEquals(false, resolveSubtype(typeOf<MutableList<Map<Int, *>>>(), expanded))
    }

    private class Unknown<T>

    @Test fun unknownVarianceMustNotBecomeAnIncorrectAnswer() {
        assertNull(resolveSubtype(typeOf<Unknown<String>>(), typeOf<Unknown<CharSequence>>()))
        assertEquals(true, resolveSubtype(typeOf<Unknown<String>>(), typeOf<Unknown<*>>()))
        assertEquals(false, resolveSubtype(typeOf<String?>(), typeOf<CharSequence>()))
    }

    @Test fun erasedKotlinCollectionClassifiersDoNotEraseMutability() {
        assertEquals(false, resolveSubtype(typeOf<MutableList<String>>(), typeOf<MutableList<Any>>()))
        assertEquals(false, resolveSubtype(typeOf<List<String>>(), typeOf<MutableList<String>>()))
        assertEquals(false, resolveSubtype(typeOf<MutableMap<String, String>>(), typeOf<MutableMap<String, Any>>()))
        assertEquals(true, resolveSubtype(typeOf<MutableList<String>>(), typeOf<List<Any>>()))
        assertEquals(true, resolveSubtype(typeOf<MutableIterable<String>>(), typeOf<MutableIterable<Any>>()))
        assertEquals(false, resolveSubtype(typeOf<Collection<String>>(), typeOf<MutableCollection<*>>()))
    }

    @Test fun anUnrecognizedCollectionTokenDoesNotImplyMutability() {
        val unknown = object : KType by typeOf<MutableList<String>>() {}
        assertNull(resolveSubtype(unknown, typeOf<MutableList<String>>()))
        assertNull(resolveSubtype(typeOf<List<String>>(), unknown))
    }

    @Test fun projectionDirectionAndNullabilitySurviveRecursiveComparison() {
        assertEquals(true, resolveSubtype(typeOf<List<List<String>>>(), typeOf<List<Collection<CharSequence?>>>()))
        assertEquals(true, resolveSubtype(typeOf<(Any) -> String>(), typeOf<(String) -> CharSequence>()))
        assertEquals(false, resolveSubtype(typeOf<(String) -> String>(), typeOf<(Any) -> CharSequence>()))
        assertEquals(true, resolveSubtype(typeOf<Array<String>>(), typeOf<Array<out CharSequence>>()))
        assertEquals(false, resolveSubtype(typeOf<Array<String>>(), typeOf<Array<CharSequence>>()))
        assertEquals(true, resolveSubtype(typeOf<List<*>>(), typeOf<List<Any?>>()))
        assertEquals(false, resolveSubtype(typeOf<List<*>>(), typeOf<List<Any>>()))
    }
}
