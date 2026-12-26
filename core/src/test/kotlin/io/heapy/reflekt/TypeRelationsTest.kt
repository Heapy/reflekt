package io.heapy.reflekt

import io.heapy.reflekt.types.resolveSubtype
import kotlin.reflect.typeOf
import kotlin.test.*

class TypeRelationsTest {
    private class Unknown<T>

    @Test fun unknownVarianceMustNotBecomeAnIncorrectAnswer() {
        assertNull(resolveSubtype(typeOf<Unknown<String>>(), typeOf<Unknown<CharSequence>>()))
        assertEquals(true, resolveSubtype(typeOf<Unknown<String>>(), typeOf<Unknown<*>>()))
        assertEquals(false, resolveSubtype(typeOf<String?>(), typeOf<CharSequence>()))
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
