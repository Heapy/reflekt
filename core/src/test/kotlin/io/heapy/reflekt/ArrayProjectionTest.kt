package io.heapy.reflekt

import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.project
import kotlin.reflect.*
import kotlin.test.*

class ArrayProjectionTest {
    private class Carrier<T>
    private class Bounded<U : Number>

    private val builder = MetadataBuilder().apply { declare(Carrier::class, "T", KVariance.INVARIANT) }
    private val element = builder.parameterType(0, false)
    private val key = element.classifier as KTypeParameter

    private fun array(slot: KTypeProjection, nullable: Boolean = false) =
        builder.classType(Array<Any?>::class, nullable, false, slot)

    private fun verify(source: KType, binding: KTypeProjection, expected: KType) {
        val actual = assertNotNull(source.project(mapOf(key to binding)))
        // KType equality alone can miss an incorrect JVM component after substitution.
        assertEquals((expected.classifier as KClass<*>).java, (actual.classifier as KClass<*>).java)
        assertEquals(expected, actual)
        assertEquals(expected.arguments, actual.arguments)
        assertEquals(expected.isMarkedNullable, actual.isMarkedNullable)
    }

    @Test fun projectionsChooseTheReadComponentAndBoxPrimitiveElements() {
        val template = array(KTypeProjection.invariant(element))
        val text = typeOf<String>()
        verify(template, KTypeProjection.invariant(typeOf<Int>()), typeOf<Array<Int>>())
        verify(template, KTypeProjection.invariant(typeOf<Int?>()), typeOf<Array<Int?>>())
        verify(template, KTypeProjection.invariant(typeOf<IntArray>()), typeOf<Array<IntArray>>())
        verify(template, KTypeProjection.covariant(text), typeOf<Array<out String>>())
        verify(template, KTypeProjection.contravariant(text), typeOf<Array<in String>>())
        verify(template, KTypeProjection.STAR, typeOf<Array<*>>())
        assertEquals(element, template.arguments.single().type)
    }

    @Test fun aSecondSubstitutionRefinesTheErasedUpperBound() {
        val variables = MetadataBuilder().apply {
            declare(Bounded::class, "U", KVariance.INVARIANT)
            bounds(0, typeOf<Number>())
        }
        val bounded = variables.parameterType(0, false)
        val source = array(KTypeProjection.invariant(element))
        val partial = assertNotNull(source.project(mapOf(key to KTypeProjection.invariant(bounded))))
        assertEquals(Array<Number>::class.java, (partial.classifier as KClass<*>).java)
        assertSame(bounded, partial.arguments.single().type)
        val binding = (bounded.classifier as KTypeParameter) to KTypeProjection.invariant(typeOf<Double>())
        assertEquals(typeOf<Array<Double>>(), partial.project(mapOf(binding)))
    }

    @Test fun eachArrayRankKeepsItsOwnProjectionAndNullability() {
        val inner = array(KTypeProjection.covariant(builder.parameterType(0, true)), nullable = true)
        val outer = array(KTypeProjection.invariant(inner), nullable = true)
        verify(outer, KTypeProjection.invariant(typeOf<Int>()), typeOf<Array<Array<out Int?>?>?>())
        verify(outer, KTypeProjection.invariant(typeOf<String>()), typeOf<Array<Array<out String?>?>?>())
        val consumer = array(KTypeProjection.contravariant(element))
        verify(array(KTypeProjection.invariant(consumer)), KTypeProjection.invariant(typeOf<Int>()),
            typeOf<Array<Array<in Int>>>())
    }
}
