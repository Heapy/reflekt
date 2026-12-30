package io.heapy.reflekt

import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.types.*
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*
import kotlin.test.*

class ProjectionIntegrityTest {
    @Test fun aTypeVariableCannotAcquireArgumentsDuringReprojection() {
        val builder = MetadataBuilder()
        builder.declare(Owner::class, "T", KVariance.INVARIANT)
        val token = builder.parameterType(0, false)
        val key = assertIs<KTypeParameter>(token.classifier)
        assertEquals(token, key.token(emptyList(), false))
        assertFailsWith<IllegalArgumentException> { key.token(listOf(KTypeProjection.STAR), false) }
    }

    @Suppress("REDUNDANT_PROJECTION")
    @Test fun aMarkedMutableProjectionRetainsItsViewWhenTheOwnerIsBound() {
        val builder = MetadataBuilder()
        builder.declare(Owner::class, "T", KVariance.INVARIANT)
        val token = builder.parameterType(0, false)
        val key = assertIs<KTypeParameter>(token.classifier)
        val mutable = builder.projectedClassType(Iterator::class, true, true, intArrayOf(0),
            KTypeProjection.covariant(token))
        val projected = assertNotNull(mutable.project(mapOf(key to KTypeProjection.invariant(typeOf<String>()))))
        assertEquals(typeOf<MutableIterator<out String>?>(), projected)
        assertNotEquals(typeOf<Iterator<out String>?>(), projected)
    }

    private class Owner<T>

    @Test fun creatingATypeFromAnotherTypesArgumentsDoesNotInheritItsDeclarationMarker() {
        val original = MetadataBuilder().extensionType(typeOf<(String) -> Int>(), ExtensionFunctionType())
        val inputs = original.arguments
        val copy = projectType(requireNotNull(original.classifier), inputs, nullable = true)
        assertEquals(inputs, copy.arguments)
        assertTrue(copy.isMarkedNullable)
        assertEquals(emptyList(), copy.annotationSource().annotations)
        assertIs<ExtensionFunctionType>(original.annotationSource().annotations.single())
        val nested = projectType(Owner::class, listOf(KTypeProjection.invariant(original)), false)
        val inner = requireNotNull(nested.arguments.single().type)
        assertIs<ExtensionFunctionType>(inner.annotationSource().annotations.single())
    }

    @Test fun customClassArityComesFromTheMirrorAndItsIdentitySurvivesProjection() {
        val parameters = MetadataBuilder().apply { declare(Owner::class, "T", KVariance.INVARIANT) }
        val parameter = parameters.parameterType(0, false).classifier as KTypeParameter
        var reads = 0
        val mirror = object : KClass<String> by String::class, ClassBasedDeclarationContainer {
            override val jClass: Class<*> get() = error("Unexpected JVM class")
            override val typeParameters get() = listOf(parameter).also { reads++ }
        }
        for (nullable in listOf(false, true)) {
            val arguments = mutableListOf(KTypeProjection.STAR)
            val token = projectType(mirror, arguments, nullable)
            arguments.clear()
            assertSame(mirror, token.classifier)
            assertEquals(listOf(KTypeProjection.STAR), token.arguments)
            assertEquals(nullable, token.isMarkedNullable)
        }
        val failure = assertFailsWith<IllegalArgumentException> { projectType(mirror, emptyList(), false) }
        assertEquals("Class declares 1 type parameters, but 0 were provided.", failure.message)
        assertEquals(3, reads)
    }

    @Test fun changingTheSourceOrReturnedProjectionsCannotRewriteAnInstalledType() {
        val variables = MetadataBuilder().apply { declare(Owner::class, "T", KVariance.INVARIANT) }
        val strict = variables.definiteParameterType(0)
        val text = KTypeProjection.invariant(typeOf<String>())
        val bound = KTypeProjection.invariant(strict)
        for (element in listOf(text, bound)) {
            for (nullable in listOf(false, true)) {
                val input = mutableListOf(KTypeProjection.STAR, element)
                val token = projectType(Pair::class, input, nullable)
                val original = input.toList()
                input.clear()
                assertEquals(original, token.arguments)
                val exposed = token.arguments as MutableList<KTypeProjection>
                assertFailsWith<UnsupportedOperationException> { exposed[1] = KTypeProjection.invariant(typeOf<Int>()) }
                assertEquals(original, token.arguments)
                assertEquals(nullable, token.isMarkedNullable)
            }
        }
    }

    @Test fun allStarAndForeignArgumentsRetainOrderAndNullabilityAtEachArity() {
        val foreign = object : KType by typeOf<String>() {}
        val value = KTypeProjection.invariant(foreign)
        for ((key, arguments) in listOf(
            Owner::class to listOf(value),
            Pair::class to listOf(KTypeProjection.STAR, value),
            Triple::class to listOf(value, KTypeProjection.STAR, value),
        )) {
            for (nullable in listOf(false, true)) {
                val input = arguments.toMutableList()
                val token = projectType(key, input, nullable)
                input.clear()
                assertEquals(key, token.classifier)
                assertEquals(nullable, token.isMarkedNullable)
                assertEquals(arguments, token.arguments)
                assertSame(foreign, token.arguments.first { it.type != null }.type)
            }
        }
    }

    @Test fun mutableProjectionIsPreservedThroughANestedDefinitelyNonNullUse() {
        val parameters = MetadataBuilder().apply { declare(Owner::class, "T", KVariance.INVARIANT) }
        val raw = parameters.parameterType(0, false)
        val strict = parameters.definiteParameterType(0)
        val key = raw.classifier as KTypeParameter
        val mutable = parameters.classType(List::class, true, true, KTypeProjection.invariant(raw))
        val first = assertNotNull(strict.project(mapOf(key to KTypeProjection.invariant(mutable))))
        val second = assertNotNull(first.project(mapOf(key to KTypeProjection.invariant(typeOf<String>()))))
        assertEquals(true, second.mutableProjection(List::class))
        assertEquals(true, resolveSubtype(second, typeOf<MutableList<String>>()))
        assertEquals(false, resolveSubtype(typeOf<List<String>>(), second))
        assertEquals(typeOf<MutableList<String>?>(), second.asNullable())
    }
}
