package io.heapy.reflekt

import io.heapy.reflekt.types.projectType
import io.heapy.reflekt.types.resolveSubtype
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProjectedContainerTest {
    private fun relation(expected: Boolean, source: KType, target: KType) {
        assertEquals(expected, resolveSubtype(source, target), "$source <: $target")
    }

    @Test fun javaCapturesIntersectTheProjectionWithThePlatformUpperBound() {
        // K2 and Full narrow the captured read type, even when the Java class is its own target.
        relation(true, typeOf<ArrayList<out Number?>>(), typeOf<List<Number>>())
        relation(true, typeOf<ArrayList<out Int?>>(), typeOf<ArrayList<out Number>>())
        relation(true, typeOf<java.util.Vector<out Int?>>(), typeOf<MutableCollection<out Number>>())
        relation(true, typeOf<java.util.ArrayDeque<out Nothing?>>(), typeOf<java.util.ArrayDeque<out String>>())
        relation(true, typeOf<HashSet<out Int?>>(), typeOf<Set<Number>>())
        relation(true, typeOf<HashMap<String?, out Int?>>(), typeOf<Map<String?, Number>>())
        relation(true, typeOf<ArrayList<out Number?>?>(), typeOf<List<Number>?>())
        relation(false, typeOf<ArrayList<out Number?>?>(), typeOf<List<Number>>())
    }

    @Test fun aJavaCaptureOnlyNarrowsTheOuterReadType() {
        val source = typeOf<ArrayList<out MutableList<String?>?>>()
        relation(true, source, typeOf<List<Collection<CharSequence?>>>())
        relation(false, source, typeOf<List<Collection<CharSequence>>>())
        relation(false, typeOf<ArrayList<out List<String>?>>(), typeOf<List<MutableList<String>>>())
        relation(false, typeOf<ArrayList<out Number?>>(), typeOf<List<Int>>())
        relation(false, typeOf<ArrayList<out Int?>>(), typeOf<MutableList<in Int>>())
        relation(false, typeOf<ArrayList<out Int?>>(), typeOf<MutableList<Int>>())
        relation(false, typeOf<ArrayList<in Int?>>(), typeOf<List<Number>>())
        relation(false, typeOf<ArrayList<Number?>>(), typeOf<List<Number>>())
    }

    @Test fun writingNothingIsValidEvenWhenAProjectionCannotConsumeValues() {
        relation(true, typeOf<MutableList<*>>(), typeOf<MutableList<in Nothing>>())
        relation(true, typeOf<MutableList<out Number>>(), typeOf<MutableCollection<in Nothing>>())
        relation(true, typeOf<Comparable<*>>(), typeOf<Comparable<Nothing>>())
        relation(true, typeOf<MutableList<out Nothing>>(), typeOf<MutableList<Nothing>>())
        relation(false, typeOf<MutableList<out Nothing?>>(), typeOf<MutableList<Nothing>>())
        relation(false, typeOf<MutableList<*>>(), typeOf<MutableList<Nothing>>())
        relation(false, typeOf<MutableList<*>>(), typeOf<MutableList<in Nothing?>>())
        relation(false, typeOf<MutableList<*>>(), typeOf<MutableList<in Void>>())
    }

    @Test fun onlyFlexibleJavaParentsAllowANullWriteThroughAnOutProjection() {
        relation(true, typeOf<java.util.Vector<out Nothing?>>(), typeOf<MutableList<Nothing?>>())
        relation(true, typeOf<ArrayList<*>>(), typeOf<java.util.AbstractList<in Nothing?>>())
        relation(false, typeOf<ArrayList<*>>(), typeOf<MutableList<in Nothing?>>())
        relation(false, typeOf<java.util.Vector<*>>(), typeOf<java.util.Vector<in Nothing?>>())
        relation(false, typeOf<java.util.Vector<out Void?>>(), typeOf<MutableList<Nothing?>>())
    }

    @Test fun kotlinDeclarationsKeepNullableUpperBoundsEvenWithJavaAncestors() {
        val numbers = typeOf<List<Number>>()
        for (source in listOf(
            typeOf<MutableList<out Int?>>(), typeOf<ArrayDeque<out Int?>>(), typeOf<AbstractMutableList<out Int?>>(),
        )) {
            relation(false, source, numbers)
            relation(true, source, typeOf<List<Number?>>())
        }
        relation(false, typeOf<Array<out Int?>>(), typeOf<Array<out Number>>())
    }

    private class Foreign<T>

    @Test fun anUnknownReadBoundCannotEraseADefinitiveWriteRejection() {
        val source = typeOf<MutableList<out Foreign<Int>>>()
        assertNull(resolveSubtype(source, typeOf<List<Foreign<Number>>>()))
        relation(false, source, typeOf<MutableList<Foreign<Number>>>())
    }

    @Test fun anOpaqueTargetCannotBeRebuiltAsANullableCollection() {
        val opaque = object : KType by typeOf<MutableList<String>>() {}
        val argument = listOf(KTypeProjection.invariant(opaque))
        val vector = projectType(java.util.Vector::class, argument, nullable = false)
        val parent = projectType(java.util.AbstractList::class, argument, nullable = false)
        relation(true, vector, parent)
        val target = projectType(List::class, argument, nullable = false)
        assertNull(resolveSubtype(typeOf<ArrayList<out MutableList<String>?>>(), target))
        relation(false, typeOf<ArrayList<MutableList<String>?>>(), target)
    }
}
