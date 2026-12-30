package io.heapy.reflekt

import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.types.*
import kotlin.jvm.internal.Reflection
import kotlin.reflect.*
import kotlin.test.*

class DefiniteBoundTest {
    private class Box<T>

    private fun parameter(bound: KType, block: (KType, KType) -> Unit) {
        buildMetadata {
            declare(Box::class, "T", KVariance.INVARIANT)
            bounds(0, bound)
            block(parameterType(0, false), definiteParameterType(0))
        }
    }

    @Test fun opaqueTokensDoNotTurnPlainParametersIntoIntersections() {
        parameter(typeOf<Any?>()) { raw, definite ->
            val parameter = raw.classifier as KTypeParameter
            assertFalse(raw.isDefinite(parameter))
            assertFalse(object : KType by raw {}.isDefinite(parameter))
            assertTrue(definite.isDefinite(parameter))
            val list = List::class.token(listOf(KTypeProjection.invariant(definite)), false)
            assertFalse(list.hasTypeMarkers())
            assertTrue(list.hasTypeMarkers(includeDefinite = true))
            assertFalse(typeOf<List<*>>().hasTypeMarkers(includeDefinite = true))
        }
    }

    @Test fun aNonNullBoundCanAlreadyGuaranteeTheIntersection() {
        parameter(typeOf<Number>()) { raw, definite ->
            assertNotEquals(raw, definite)
            assertEquals(true, resolveSubtype(raw, definite))
            assertEquals(true, resolveSubtype(definite, raw))
        }
        parameter(typeOf<Number?>()) { raw, definite ->
            assertEquals(false, resolveSubtype(raw, definite))
            assertEquals(true, resolveSubtype(definite, raw))
            assertEquals(false, resolveSubtype(raw, typeOf<Number>()))
            assertEquals(true, resolveSubtype(definite, typeOf<Number>()))
            assertEquals(false, resolveSubtype(definite, typeOf<Int>()))
            assertEquals(true, resolveSubtype(definite, typeOf<Any>()))
        }
    }

    @Test fun unknownCollectionMutabilityCannotBeGuessedWhenRemovingNullability() {
        val foreign = object : KType by typeOf<List<String>>() {}
        parameter(typeOf<List<String>?>()) { raw, definite ->
            assertEquals(false, resolveSubtype(raw, foreign))
            assertNull(resolveSubtype(definite, foreign))
            assertEquals(true, resolveSubtype(definite, typeOf<List<String>>()))
        }
    }

    @Test fun anOpaqueSourceCannotBeRejectedEvenAgainstADefiniteParameter() {
        val opaque = object : KType by typeOf<String>() { override val classifier: KClassifier? = null }
        parameter(typeOf<Any?>()) { raw, definite ->
            assertNull(resolveSubtype(opaque, definite))
            assertEquals(false, resolveSubtype(typeOf<String>(), definite))
            assertNull(resolveSubtype(typeOf<String>(), raw))
        }
    }

    @Test fun directRootClassDoesNotNeedACompiledClosure() {
        val root = buildMetadata { superclasses(listOf(Any::class)) }
        assertEquals(listOf<KClass<*>>(Any::class), root.allSuperclasses)
    }

    @Test fun aSecondProjectionCanUseTheWitnessFoundAfterARecursiveRead() {
        val builder = MetadataBuilder()
        builder.declare(Box::class, "A", KVariance.INVARIANT)
        builder.declare(Box::class, "B", KVariance.INVARIANT)
        val first = builder.parameterType(0, false)
        val second = builder.parameterType(1, false)
        builder.bounds(0, second, typeOf<Number>())
        builder.bounds(1, first)
        val pair = builder.classType(Pair::class, false, false,
            KTypeProjection.invariant(first), KTypeProjection.invariant(second))
        assertEquals(true, resolveSubtype(pair, typeOf<Pair<Number, Number>>()))
        assertNull(resolveSubtype(pair, typeOf<Pair<Number, CharSequence>>()))
    }

    @Test fun intersectionsKeepTheirIdentityThroughNestedAndRepeatedSubstitution() {
        parameter(typeOf<Any?>()) { raw, definite ->
            val key = raw.classifier as KTypeParameter
            fun substitute(type: KType, into: KType) =
                type.project(mapOf(key to KTypeProjection.invariant(into)))
            val wrapped = DefinitelyNotNull(object : KType by raw {})
            assertNotEquals<KType>(wrapped, definite)
            assertEquals(true, resolveSubtype(wrapped, definite))
            val list = List::class.token(listOf(KTypeProjection.invariant(raw)), false)
            val concrete = assertNotNull(substitute(definite, typeOf<List<String>?>()))
            assertEquals(typeOf<List<String>>().toString(), concrete.toString())
            assertEquals(typeOf<List<String>>().hashCode(), concrete.hashCode())
            assertEquals(2, setOf(definite, concrete).size)
            assertSame(concrete, substitute(definite, concrete))
            val strictList = assertNotNull(substitute(definite, list))
            val nested = assertNotNull(substitute(strictList, typeOf<String>()))
            assertEquals(concrete, nested)
            assertEquals(concrete.hashCode(), nested.hashCode())
            assertEquals(1, setOf(nested, concrete).size)
            val opaque = object : KType by typeOf<String?>() { override val classifier: KClassifier? = null }
            assertNull(substitute(definite, opaque))
            assertNull(substitute(definite, object : KType by typeOf<MutableList<String>?>() {}))
        }
    }

    @Test fun removingNullFromBottomPreservesTheDifferenceBetweenNothingAndVoid() {
        parameter(typeOf<Any?>()) { raw, definite ->
            val key = raw.classifier as KTypeParameter
            fun projected(type: KType) = assertNotNull(definite.project(mapOf(key to KTypeProjection.invariant(type))))
            val bottom = projected(Reflection.nothingType(typeOf<Void?>()))
            val boxed = projected(typeOf<Void?>())
            assertTrue(bottom.isBottom())
            assertFalse(bottom.isMarkedNullable)
            assertFalse(boxed.isBottom())
            assertEquals(true, resolveSubtype(bottom, typeOf<String>()))
            assertEquals(false, resolveSubtype(boxed, typeOf<String>()))
        }
    }

    @Test fun aCompiledClosureCannotExposeAnOpaqueClassifierAsANonNullClass() {
        val opaque = object : KType by typeOf<Unit>() { override val classifier: KClassifier? = null }
        val metadata = buildMetadata { allSupertypes(listOf(listOf(opaque))) }
        assertNull(metadata.allSuperclasses)
        assertFailsWith<NullPointerException> { linkedSuperclasses(listOf(listOf(opaque))) }
    }
}
