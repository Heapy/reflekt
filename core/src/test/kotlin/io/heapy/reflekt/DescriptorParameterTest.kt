package io.heapy.reflekt

import io.heapy.reflekt.invocation.DescriptorVariables
import io.heapy.reflekt.invocation.indexedClassifier
import io.heapy.reflekt.metadata.DefinitelyNotNull
import io.heapy.reflekt.metadata.DescriptorSignature
import io.heapy.reflekt.model.FUNCTION_PUBLIC
import kotlin.jvm.internal.Reflection
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*
import kotlin.test.*

class DescriptorParameterTest {
    @Test fun successfulResolutionStopsConsultingTheProvidersBound() {
        val classes = HeaderClasses()
        var available = true
        val bound = object : KType by classes.token() {
            override val classifier: KClassifier get() {
                check(available) { "A resolved classifier revisited its provider" }
                return classes.child
            }
        }
        val exposed = DescriptorVariables.deferred(variable(bound))
        assertTrue(classes.reads.isEmpty())
        assertEquals("T", exposed.name)
        assertEquals(listOf("child", "base"), classes.reads)
        available = false
        assertTrue(exposed.isReified)
        assertEquals(KVariance.OUT, exposed.variance)
        assertSame(bound, exposed.upperBounds.single())
    }

    @Test fun anUnrepresentableFlexibleCollectionKeepsItsOriginalBounds() {
        val parameter = variable(HeaderClasses().token())
        val argument = KTypeProjection.invariant(Reflection.typeOf(parameter))
        val lower = Reflection.mutableCollectionType(TypeReference(List::class, listOf(argument), false))
        val upper = TypeReference(List::class, listOf(argument), true)
        val platform = Reflection.platformType(lower, upper)
        val signature = TypeReference(Function0::class, listOf(KTypeProjection.invariant(platform)), false)
        val variables = assertIs<DescriptorVariables>(
            DescriptorSignature.variables(emptyList(), signature, FUNCTION_PUBLIC, false, genericOwner = true, property = false)
        )
        assertSame(platform, variables.result)
    }

    private class Owner<T>

    private fun variable(vararg bounds: KType, owner: Any = Owner::class): KTypeParameter =
        Reflection.typeParameter(owner, "T", KVariance.OUT, true).also {
            Reflection.setUpperBounds(it, *bounds)
        }

    private fun HeaderClasses.token() = TypeReference(child, emptyList(), false)

    @Test fun eachPublicReadCanBeTheFirstToResolveAClassBound() {
        for (access in listOf<(KTypeParameter, KType) -> Unit>(
            { it, _ -> assertEquals("T", it.name) },
            { it, _ -> assertEquals(KVariance.OUT, it.variance) },
            { it, _ -> assertTrue(it.isReified) },
            { it, raw -> assertEquals(listOf(raw), it.upperBounds) },
        )) {
            val classes = HeaderClasses()
            val bound = classes.token()
            val original = variable(bound)
            val exposed = DescriptorVariables.deferred(original)
            assertNotSame(original, exposed)
            assertEquals(exposed, exposed)
            assertFalse(exposed.equals("T"))
            assertTrue(classes.reads.isEmpty())
            access(exposed, bound)
            assertEquals(listOf("child", "base"), classes.reads)
            assertEquals(original, exposed)
            assertEquals(exposed, original)
            assertNotEquals(variable(bound, owner = String::class), exposed)
            assertNotEquals(exposed, variable(bound, owner = String::class))
            assertEquals(listOf("child", "base"), classes.reads)
        }
    }

    @Test fun onlyReachableClassBoundsNeedDeferredHeaders() {
        val classes = HeaderClasses()
        val recursive = variable(classes.token())
        val variableBound = TypeReference(recursive, emptyList(), false)
        for (original in listOf(
            variable(typeOf<Any?>()), variable(typeOf<List<*>>()), variable(typeOf<Map<*, String>>()),
            variable(variableBound), variable(classes.token(), owner = "method"),
        )) {
            assertSame(original, DescriptorVariables.deferred(original))
        }
        val nested = TypeReference(Map::class, listOf(KTypeProjection.STAR, KTypeProjection.covariant(classes.token())), true)
        val original = variable(typeOf<CharSequence>(), nested)
        val exposed = DescriptorVariables.deferred(original)
        assertNotSame(original, exposed)
        assertTrue(classes.reads.isEmpty())
        assertEquals(listOf(typeOf<CharSequence>(), nested), exposed.upperBounds)
        assertEquals(listOf("child", "base"), classes.reads)
    }

    @Test fun nestedExposurePreservesStarsVarianceNullabilityAndIntersections() {
        val classes = HeaderClasses()
        val original = variable(classes.token())
        val type = TypeReference(original, emptyList(), true)
        val pair = TypeReference(Pair::class, listOf(
            KTypeProjection.contravariant(type), KTypeProjection.covariant(DefinitelyNotNull(TypeReference(original, emptyList(), false))),
        ), true)
        val outer = TypeReference(Map::class, listOf(KTypeProjection.STAR, KTypeProjection.invariant(pair)), false)
        val signature = TypeReference(Function0::class, listOf(KTypeProjection.invariant(outer)), false)
        val variables = assertIs<DescriptorVariables>(
            DescriptorSignature.variables(emptyList(), signature, FUNCTION_PUBLIC, false, genericOwner = true, property = false)
        )
        val external = object : KType by outer {}
        assertSame(external, variables.expose(external))
        val simple = typeOf<List<*>>()
        assertSame(simple, variables.expose(simple))
        val result = variables.result
        assertSame(result, variables.result)
        assertFalse(result.isMarkedNullable)
        assertEquals(KTypeProjection.STAR, result.arguments.first())
        val projected = result.arguments.last().type!!
        assertEquals(Pair::class, projected.classifier)
        assertTrue(projected.isMarkedNullable)
        val (left, right) = projected.arguments
        assertEquals(KVariance.IN, left.variance)
        assertTrue(left.type!!.isMarkedNullable)
        assertNotSame(original, left.type!!.classifier)
        assertEquals(KVariance.OUT, right.variance)
        val definite = assertIs<DefinitelyNotNull>(right.type)
        assertFalse(definite.isMarkedNullable)
        assertNotSame(original, definite.classifier)
        assertTrue(classes.reads.isEmpty())
        val resolved = indexedClassifier(definite)
        assertEquals(listOf("child", "base"), classes.reads)
        assertEquals(original, resolved)
        assertEquals(outer, result)
    }
}
