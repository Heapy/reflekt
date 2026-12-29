package io.heapy.reflekt.fallback

import io.heapy.reflekt.model.ClassOperation
import kotlin.reflect.KClass
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.full.createType
import kotlin.reflect.full.starProjectedType
import kotlin.reflect.typeOf
import kotlin.test.*

class FullTypeTest {
    @Target(AnnotationTarget.TYPE)
    private annotation class Marker(val value: String)

    private val marker = Marker("original")
    private val projections = listOf(KTypeProjection.STAR, KTypeProjection.invariant(typeOf<String>()))

    private class Outer<A> { inner class Child<B> }

    @Test fun customClassParametersAreReadOnceBeforeFreezingTheArguments() {
        var reads = 0
        val mirror = object : KClass<String> by String::class {
            override val typeParameters get() = Pair::class.typeParameters.also { reads++ }
        }
        val inputs = projections.toMutableList()
        val markers = mutableListOf(marker)
        val type = FullFallback().createType(mirror, inputs, true, markers)
        inputs.clear()
        markers.clear()
        assertSame(mirror, type.classifier)
        assertEquals(projections, type.arguments)
        assertEquals(listOf<Annotation>(marker), type.annotations)
        assertTrue(type.isMarkedNullable)
        assertEquals(1, reads)
        val invalid = object : AbstractList<KTypeProjection>() {
            override val size = 1
            override fun get(index: Int): KTypeProjection = error("Unexpected argument read")
        }
        assertFailsWith<IllegalArgumentException> { FullFallback().createType(mirror, invalid, false, emptyList()) }
        assertEquals(2, reads)
    }

    @Test fun projectedStarsRemainNativeForInnerClassesAndArrays() {
        val classes = listOf(
            Pair::class, Outer.Child::class, Array<String>::class,
            Array<IntArray>::class, IntArray::class, Map::class, Function2::class, String::class,
        )
        for (owner in classes) {
            val native = owner.starProjectedType
            val actual = assertIs<KType>(FullFallback().classValue(owner, ClassOperation.STAR_PROJECTED_TYPE))
            if (actual.arguments.isNotEmpty()) {
                assertFailsWith<UnsupportedOperationException> { (actual.arguments as MutableList).clear() }
            }
            assertEquals(native, actual, owner.toString())
            assertEquals(actual, native, owner.toString())
            assertEquals(native.hashCode(), actual.hashCode())
            assertEquals(native.classifier, actual.classifier)
            assertEquals(native.arguments, actual.arguments)
        }
    }

    @Test fun invalidArityDoesNotVisitArgumentsOrAnnotations() {
        fun <T> unreadable() = object : AbstractList<T>() {
            override val size = 1
            override fun get(index: Int): T = error("element read before arity check")
        }
        val native = assertFailsWith<IllegalArgumentException> {
            Pair::class.createType(unreadable(), false, unreadable())
        }
        val actual = assertFailsWith<IllegalArgumentException> {
            FullFallback().createType(Pair::class, unreadable(), false, unreadable())
        }
        assertEquals(native.message, actual.message)
    }

    @Test fun callerCanReuseProjectionAndAnnotationListsAfterTypeCreation() {
        val inputs = projections.toMutableList()
        val annotations = mutableListOf(marker)
        val type = FullFallback().createType(Pair::class, inputs, true, annotations)
        val native = Pair::class.createType(projections, true, listOf(marker))
        val hash = type.hashCode()
        inputs.clear()
        annotations.clear()

        assertEquals(projections, type.arguments)
        assertEquals(listOf<Annotation>(marker), type.annotations)
        assertEquals(native, type)
        assertEquals(type, native)
        assertEquals(hash, type.hashCode())
        assertEquals(native.hashCode(), hash)
    }

    @Test fun theAnnotationViewCannotRewriteAnInstalledType() {
        val type = FullFallback().createType(Pair::class, projections, false, mutableListOf(marker))
        assertFailsWith<UnsupportedOperationException> { (type.annotations as MutableList).clear() }
        assertEquals(listOf<Annotation>(marker), type.annotations)
    }

    @Test fun theProjectionViewCannotRewriteAnInstalledType() {
        val type = FullFallback().createType(Pair::class, projections.toMutableList(), false, listOf(marker))
        assertFailsWith<UnsupportedOperationException> { (type.arguments as MutableList).clear() }
        assertEquals(projections, type.arguments)
    }
}
