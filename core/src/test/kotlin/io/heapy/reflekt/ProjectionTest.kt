package io.heapy.reflekt

import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.types.*
import kotlin.reflect.*
import kotlin.test.*

private class ProjectionOwner<T> {
    inner class Slot<U>
    class Nested<V>
}

private fun projection(classifier: KClassifier?, vararg arguments: KTypeProjection) = object : KType by typeOf<Unit>() {
    override val classifier = classifier
    override val arguments = arguments.toList()
}

class ProjectionTest {
    private val int = KTypeProjection.invariant(typeOf<Int>())
    private val text = KTypeProjection.invariant(typeOf<String>())

    @Test fun projectedClassTypesValidateTheGeneratedPositions() {
        val builder = MetadataBuilder()
        val first = KTypeProjection.contravariant(typeOf<String>())
        val last = KTypeProjection.covariant(typeOf<Int>())
        for (positions in listOf(intArrayOf(), intArrayOf(-1), intArrayOf(2), intArrayOf(1, 0), intArrayOf(1, 1))) {
            assertFailsWith<IllegalArgumentException> {
                builder.projectedClassType(Function1::class, false, false, positions, first, last)
            }
        }
        for (invalid in listOf(int, KTypeProjection.STAR)) {
            assertFailsWith<IllegalArgumentException> {
                builder.projectedClassType(Function1::class, false, false, intArrayOf(1), first, invalid)
            }
        }
    }

    @Test fun projectionPositionsAreImmutableAndCoexistWithTheReceiverAnnotation() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "T", KVariance.INVARIANT)
        builder.bounds(0, typeOf<Any?>())
        val variable = builder.parameterType(0, false)
        val bindings = mapOf(variable.classifier as KTypeParameter to text)
        val positions = intArrayOf(0, 1)
        val token = builder.projectedClassType(Function1::class, false, false, positions,
            KTypeProjection.contravariant(variable), KTypeProjection.covariant(typeOf<Int>()))
        positions.fill(-1)
        assertFails { (token.arguments as MutableList).clear() }
        assertTrue(token.annotationSource().annotations.isEmpty())
        val receiver = assertNotNull(builder.extensionType(token, ExtensionFunctionType()).asNullable())
        val retained = assertNotNull(receiver.projectMember(bindings, null, false, true))
        assertEquals(listOf(KVariance.IN, KVariance.OUT), retained.arguments.map { it.variance })
        assertEquals(typeOf<String>(), retained.arguments.first().type)
        for (generic in listOf(false, true)) {
            val result = assertNotNull(receiver.projectMember(bindings, null, true, generic))
            assertEquals(typeOf<((String) -> Int)?>(), result)
            assertIs<ExtensionFunctionType>(result.annotationSource().annotations.single())
        }
        assertSame(receiver, receiver.projectMember(emptyMap(), null, true, false))
    }

    @Test fun normalizingNestedVariancePreservesTheMutableContainerAndStars() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "T", KVariance.INVARIANT)
        builder.bounds(0, typeOf<Any?>())
        val variable = builder.parameterType(0, false)
        val bindings = mapOf(variable.classifier as KTypeParameter to text)
        val view = builder.projectedClassType(List::class, true, false, intArrayOf(0), KTypeProjection.covariant(variable))
        val mutable = builder.classType(Map::class, false, true, KTypeProjection.STAR, KTypeProjection.covariant(view))
        val result = assertNotNull(mutable.projectMember(bindings, null, true, true))
        assertEquals(typeOf<MutableMap<*, out List<String>?>>(), result)
        assertNotEquals(typeOf<Map<*, List<String>?>>(), result)
        assertTrue(mutable.hasTypeMarkers())
    }

    @Test fun substitutionDoesNotRebuildUnchangedAndOpaqueMethodArguments() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "T", KVariance.INVARIANT)
        val variable = builder.parameterType(0, false)
        val key = variable.classifier as KTypeParameter
        val leaf = object : KType by typeOf<Unit>() {
            override val classifier: KClassifier? get() = error("No arguments to normalize")
        }
        val foreign = projection(null, KTypeProjection.covariant(leaf))
        val unchanged = typeOf<Map<String, List<*>>>()
        for (replacement in listOf(leaf, foreign, unchanged)) {
            val bindings = mapOf(key to KTypeProjection.invariant(replacement))
            assertSame(replacement, variable.projectMember(bindings, null, true, true))
        }
    }

    @Test fun aNestedProjectionWithUnknownMutabilityInvalidatesTheEntireSubstitution() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "T", KVariance.INVARIANT)
        val variable = builder.parameterType(0, false)
        val view = builder.projectedClassType(List::class, false, false, intArrayOf(0),
            KTypeProjection.covariant(typeOf<String>()))
        val opaque = projection(List::class, KTypeProjection.invariant(view))
        val parent = projection(Pair::class, text, KTypeProjection.invariant(opaque))
        val binding = mapOf(variable.classifier as KTypeParameter to KTypeProjection.invariant(parent))
        // A non-generic method visits the original variable before binding it.
        assertSame(parent, variable.projectMember(binding, null, true, false))
        assertNull(variable.projectMember(binding, null, true, true))
        assertSame(parent, variable.projectMember(binding, null, false, true))
    }

    @Test fun externalArgumentsAreReadOnceDuringNullabilityProjection() {
        var reads = 0
        val external = object : KType by typeOf<ProjectionOwner<Int>>() {
            override val arguments get() = listOf(int).also { reads++ }
        }
        assertEquals(typeOf<ProjectionOwner<Int>?>(), external.asNullable())
        assertEquals(1, reads)
    }

    @Test fun inheritedReceiverFunctionRetainsItsMarkerDuringSubstitution() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "T", KVariance.INVARIANT)
        builder.bounds(0, typeOf<Any?>())
        val variable = builder.parameterType(0, false)
        val input = KTypeProjection.invariant(variable)
        val raw = builder.classType(Function2::class, false, false, input, int, input)
        val handler = builder.extensionType(raw, ExtensionFunctionType())
        val projected = assertNotNull(handler.project(mapOf(variable.classifier as KTypeParameter to text)))
        val ordinary = typeOf<(String, Int) -> String>()
        assertEquals(ordinary, projected)
        assertEquals(projected, ordinary)
        assertEquals(ordinary.hashCode(), projected.hashCode())
        for (type in listOf(handler, projected, assertNotNull(projected.asNullable()))) {
            assertIs<ExtensionFunctionType>(type.annotationSource().annotations.single())
            assertTrue(type.hasTypeMarkers())
            val bound = builder.definiteParameterType(0).project(
                mapOf(variable.classifier as KTypeParameter to KTypeProjection.invariant(type)))
            assertIs<ExtensionFunctionType>(assertNotNull(bound).annotationSource().annotations.single())
            assertTrue(bound.hasTypeMarkers())
        }
    }

    @Test fun arityOfArraysAndNestedDeclarationsUsesOnlyCapturedParameters() {
        for ((token, arity) in listOf(
            typeOf<ProjectionOwner<String>.Slot<Int>>() to 2, typeOf<ProjectionOwner.Nested<Int>>() to 1,
            typeOf<Array<String>?>() to 1, typeOf<Array<IntArray>>() to 1, typeOf<IntArray>() to 0,
            typeOf<Map<String, Int>>() to 2, typeOf<Triple<String, Int, Double>>() to 3, typeOf<String>() to 0,
        )) {
            val owner = assertNotNull(token.classifier)
            assertEquals(arity, token.arguments.size)
            assertEquals(token, projectType(owner, token.arguments, token.isMarkedNullable))
            for (size in listOf(arity + 1, arity - 1).filter { it >= 0 }) {
                val failure = assertFailsWith<IllegalArgumentException> {
                    projectType(owner, List(size) { KTypeProjection.STAR }, false)
                }
                assertEquals("Class declares $arity type parameters, but $size were provided.", failure.message)
            }
        }
    }

    @Test fun boundParametersKeepIdentityAndRejectArgumentsOfTheirOwn() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "Item", KVariance.INVARIANT)
        val parameter = builder.parameterType(0, false)
        val maybe = builder.parameterType(0, true)
        val key = parameter.classifier as KTypeParameter
        assertEquals(parameter, projectType(key, emptyList(), false))
        assertEquals(maybe, projectType(key, emptyList(), true))
        val failure = assertFailsWith<IllegalArgumentException> { projectType(key, listOf(text), false) }
        assertEquals("Class declares 0 type parameters, but 1 were provided.", failure.message)
        assertEquals(true, resolveSubtype(parameter, maybe))
        assertEquals(false, resolveSubtype(maybe, parameter))
        assertNull(resolveSubtype(typeOf<String>(), parameter))
        assertNull(resolveSubtype(projection(null), typeOf<Any>()))
        assertNull(resolveSubtype(typeOf<Any>(), projection(null)))
    }

    @Test fun definitelyNotNullSurvivesSubstitutionWithoutStrengtheningPlainParameters() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "Item", KVariance.INVARIANT)
        builder.bounds(0, typeOf<CharSequence?>())
        val raw = builder.parameterType(0, false)
        val maybe = builder.parameterType(0, true)
        val strict = builder.definiteParameterType(0)
        val key = raw.classifier as KTypeParameter
        assertEquals("Item & Any", strict.toString())
        assertEquals(strict, builder.definiteParameterType(0))
        val delegated = object : KType by raw {}
        assertEquals(false, resolveSubtype(delegated, strict))
        assertEquals(false, resolveSubtype(delegated, typeOf<Any>()))
        assertEquals(true, resolveSubtype(delegated, typeOf<Any?>()))
        assertEquals(false, resolveSubtype(raw, strict))
        assertEquals(false, resolveSubtype(maybe, strict))
        assertEquals(true, resolveSubtype(strict, raw))
        assertEquals(true, resolveSubtype(strict, typeOf<CharSequence>()))
        assertEquals(false, resolveSubtype(raw, typeOf<CharSequence>()))
        assertEquals(false, resolveSubtype(typeOf<String>(), strict))
        assertEquals(maybe, strict.asNullable())
        for ((input, expected) in listOf(
            typeOf<String?>() to typeOf<String>(), typeOf<String>() to typeOf<String>(),
            typeOf<MutableList<String>?>() to typeOf<MutableList<String>>(),
            raw to strict, maybe to strict, strict to strict,
        )) {
            val bindings = mapOf(key to KTypeProjection.invariant(input))
            val result = assertNotNull(strict.project(bindings))
            if (input.classifier is KTypeParameter) assertEquals(expected, result) else {
                assertNotEquals(expected, result)
                assertNotEquals(result, expected)
                assertEquals(expected.arguments, result.arguments)
                assertEquals(expected.asNullable(), result.asNullable())
                assertEquals(true, resolveSubtype(expected, result))
                assertEquals(true, resolveSubtype(result, expected))
            }
            assertEquals(input, raw.project(bindings))
        }
    }

    @Test fun recursiveBoundsCanStillHaveAnIndependentDecisiveWitness() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "Element", KVariance.OUT)
        val token = builder.parameterType(0, false)
        builder.bounds(0, token, typeOf<Number>(), typeOf<CharSequence>())
        assertEquals(true, resolveSubtype(token, typeOf<CharSequence>()))
        assertEquals(true, resolveSubtype(token, typeOf<Number?>()))
        assertNull(resolveSubtype(token, typeOf<Boolean>()))
        val other = MetadataBuilder()
        other.declare(ProjectionOwner::class, "Constrained", KVariance.IN)
        other.bounds(0, typeOf<Number>(), typeOf<Comparable<Int>>())
        assertEquals(false, resolveSubtype(other.parameterType(0, false), typeOf<CharSequence>()))
    }

    @Test fun mutableViewsStayWritableOnlyWhereTheDeclarationAndProjectionAllowIt() {
        checkRelation(true, typeOf<AbstractMutableList<Int>>(), typeOf<MutableCollection<Int>>())
        checkRelation(false, typeOf<AbstractList<Int>>(), typeOf<MutableCollection<*>>())
        checkRelation(true, typeOf<AbstractList<Int>>(), typeOf<Collection<Number>>())
        checkRelation(false, typeOf<AbstractMap<String, Int>>(), typeOf<Map<Any, Number>>())
        checkRelation(true, typeOf<AbstractMap<String, Int>>(), typeOf<Map<String, Number>>())
        checkRelation(false, typeOf<MutableMap<Int, String>>(), typeOf<Map<Number, String>>())
        checkRelation(true, typeOf<MutableMap<Int, String>>(), typeOf<Map<*, CharSequence>>())
        checkRelation(true, typeOf<MutableIterator<String>>(), typeOf<MutableIterator<CharSequence>>())
        checkRelation(false, typeOf<MutableListIterator<String>>(), typeOf<MutableListIterator<CharSequence>>())
        checkRelation(false, typeOf<MutableList<out String>>(), typeOf<MutableList<in String>>())
        checkRelation(false, typeOf<MutableList<*>>(), typeOf<MutableList<Any?>>())
        checkRelation(true, typeOf<MutableList<in Any?>>(), typeOf<MutableList<Any?>>())
        checkRelation(false, typeOf<MutableList<in String>>(), typeOf<MutableList<Any?>>())
        checkRelation(true, typeOf<MutableList<Any>>(), typeOf<MutableList<in String>>())
        checkRelation(false, typeOf<MutableList<String>>(), typeOf<MutableList<in Any>>())
    }

    @Test fun javaViewsKeepTheEnhancedAndPlatformWriteBoundsSeparate() {
        checkRelation(true, typeOf<ArrayList<String>>(), typeOf<java.util.AbstractList<String?>>())
        checkRelation(false, typeOf<ArrayList<String>>(), typeOf<MutableList<String?>>())
        checkRelation(false, typeOf<ArrayList<String>>(), typeOf<ArrayList<String?>>())
        checkRelation(false, typeOf<MutableList<String>>(), typeOf<MutableList<String?>>())
        checkRelation(true, typeOf<java.util.AbstractList<String>>(), typeOf<MutableList<String?>>())
        checkRelation(false, typeOf<ArrayList<String?>>(), typeOf<java.util.AbstractList<String>>())
        checkRelation(true, typeOf<java.util.AbstractList<MutableList<String>>>(), typeOf<MutableList<MutableList<String>?>>())
        checkRelation(true, typeOf<ArrayList<out Any?>>(), typeOf<List<Any>>())
        checkRelation(true, typeOf<ArrayList<*>>(), typeOf<List<Any>>())
        checkRelation(false, typeOf<ArrayList<*>>(), typeOf<List<Number>>())
        checkRelation(true, typeOf<ArrayList<in Any>>(), typeOf<MutableList<Any>>())
        checkRelation(false, typeOf<ArrayList<in Any>>(), typeOf<MutableList<Any?>>())
        checkRelation(false, typeOf<ArrayList<String?>>(), typeOf<List<Any>>())
    }

    @Test fun voidAndNothingHaveDistinctSubtypingDespiteSharingAJvmClass() {
        val bottom = typeOf<List<Nothing>>().arguments.single().type!!
        val nullable = typeOf<List<Nothing?>>().arguments.single().type!!
        assertEquals(typeOf<Void>().classifier, bottom.classifier)
        assertNotEquals(typeOf<Void>(), bottom)
        checkRelation(true, bottom, typeOf<String>())
        checkRelation(false, nullable, typeOf<String>())
        checkRelation(true, nullable, typeOf<String?>())
        checkRelation(false, typeOf<Void>(), typeOf<String>())
        checkRelation(false, typeOf<Void?>(), typeOf<String?>())
        checkRelation(false, typeOf<Void>(), bottom)
        checkRelation(false, typeOf<List<Void>>(), typeOf<List<String>>())
        checkRelation(true, typeOf<List<Nothing>>(), typeOf<List<String>>())
    }

    @Test fun varianceAppliesToBothDeclarationAndUseSite() {
        checkRelation(true, typeOf<Sequence<Int>>(), typeOf<Sequence<Number>>())
        checkRelation(true, typeOf<Pair<Int, String>>(), typeOf<Pair<Number, CharSequence>>())
        checkRelation(true, typeOf<Triple<Int, String, Int>>(), typeOf<Triple<*, CharSequence, Number>>())
        checkRelation(true, typeOf<Comparable<Any>>(), typeOf<Comparable<Int>>())
        checkRelation(false, typeOf<Comparable<Int>>(), typeOf<Comparable<Number>>())
        checkRelation(true, typeOf<(Number, Any?) -> String>(), typeOf<(Int, String) -> CharSequence>())
        checkRelation(false, typeOf<() -> Any>(), typeOf<() -> String>())
        checkRelation(true, typeOf<Array<Any>>(), typeOf<Array<in String>>())
        checkRelation(false, typeOf<Array<String?>>(), typeOf<Array<out Any>>())
        checkRelation(false, typeOf<IntArray>(), typeOf<Array<*>>())
        checkRelation(false, typeOf<Array<String>>(), typeOf<IntArray>())
        checkRelation(false, typeOf<Sequence<*>>(), projection(Sequence::class, KTypeProjection.contravariant(typeOf<String>())))
        checkRelation(false, typeOf<Comparable<Any>>(), projection(Comparable::class, KTypeProjection.covariant(typeOf<Int>())))
        assertNull(resolveSubtype(typeOf<Array<Int>>(), projection(Array<Int>::class, int, text)))
    }

    @Test fun unsupportedProjectionsStayUnknownWhileClosedTypeRelationsRemainReflexive() {
        val missing = projection(null)
        assertTrue(resolveSubtype(missing, missing) == true)
        val parameter = MetadataBuilder().apply {
            declare(ProjectionOwner::class, "T", KVariance.OUT)
            bounds(0, typeOf<CharSequence>())
        }.parameterType(0, false)
        assertNull(resolveSubtype(parameter, missing))
        assertTrue(resolveSubtype(typeOf<ProjectionOwner<Int>>(), typeOf<ProjectionOwner<Int>?>()) == true)
        val foreign = projection(java.util.AbstractList::class, KTypeProjection.invariant(missing))
        assertNull(resolveSubtype(foreign, typeOf<MutableList<String?>>()))
        val opaque = projection(ArrayList::class, KTypeProjection.invariant(missing))
        assertNull(resolveSubtype(opaque, typeOf<List<Any>>()))
        assertNull(resolveSubtype(typeOf<ProjectionOwner<Int>>(), typeOf<ProjectionOwner<Number>>()))
        checkRelation(true, typeOf<ProjectionOwner<Int>>(), typeOf<ProjectionOwner<out Number>>())
        checkRelation(false, typeOf<ProjectionOwner<out Int>>(), typeOf<ProjectionOwner<in Int>>())
    }

    @Test fun substitutingSeveralVariablesRetainsNullabilityStarsAndVariance() {
        val builder = MetadataBuilder()
        for (name in listOf("Left", "Right")) builder.declare(ProjectionOwner::class, name, KVariance.INVARIANT)
        val left = builder.parameterType(0, false)
        val right = builder.parameterType(1, true)
        val vars = listOf(left, right).map { it.classifier as KTypeParameter }
        val ordered = builder.classType(Map::class, false, false,
            KTypeProjection.covariant(right), KTypeProjection.invariant(left))
        val values = listOf(KTypeProjection.covariant(typeOf<CharSequence>()), KTypeProjection.invariant(typeOf<MutableSet<Int>>()))
        val bindings = assertNotNull(vars.bind(values))
        assertEquals(vars.zip(values).toMap(), bindings)
        assertEquals(listOf(KTypeProjection.covariant(typeOf<MutableSet<Int>?>()), values.first()),
            ordered.project(bindings)!!.arguments)
        assertNull(ordered.project(mapOf(vars.first() to int)))
        assertNull(ordered.projectArguments(mapOf(vars.last() to text)))
        assertNull(missingArgument().project(bindings))
        assertNull(left.project(mapOf(vars.first() to KTypeProjection.STAR)))
        assertNull(right.project(mapOf(vars.last() to KTypeProjection.invariant(projection(null)))))
        val stars = assertNotNull(vars.bind(listOf(KTypeProjection.STAR, KTypeProjection.STAR)))
        assertEquals(typeOf<Map<*, *>>(), ordered.project(stars))
        assertEquals(typeOf<Pair<Int, *>>(), typeOf<Pair<Int, *>>().project(bindings))
        val nothing = typeOf<List<Nothing>>().arguments.single().type!!
        val optional = typeOf<List<Nothing?>>().arguments.single().type!!
        assertEquals(optional, nothing.asNullable())
        assertSame(optional, optional.asNullable())
        assertEquals(typeOf<Void?>(), typeOf<Void>().asNullable())
        assertNull(projection(null).asNullable())
    }

    private fun missingArgument() = projection(Map::class, KTypeProjection.invariant(projection(null)), text)

    @Test fun unavailableEdgesDistinguishFallbackFromAnEmptyClosure() {
        val compiled = listOf(typeOf<List<Int>>(), typeOf<Any>())
        assertEquals(compiled, linkedSupertypes(listOf(compiled)))
        assertNull(buildMetadata {}.allSupertypes)
        assertEquals(emptyList(), buildMetadata { allSupertypes(emptyList()) }.allSupertypes)
        val root = buildMetadata { supertypes(listOf(typeOf<Any>())) }
        assertSame(root.supertypes, root.allSupertypes)
        val anyOnly = buildMetadata { superclasses(listOf(Any::class)) }
        assertSame(anyOnly.superclasses, anyOnly.allSuperclasses)
        val fallback = buildMetadata { allSuperclasses(listOf(Cloneable::class)) }
        assertEquals(listOf(Cloneable::class), fallback.allSuperclasses)
        val edge = typeOf<ProjectionOwner<String>>()
        assertNull(buildMetadata { supertypes(listOf(edge)) }.allSupertypes)
        val broken = listOf(edge, projection(null))
        assertNull(buildMetadata { allSupertypes(listOf(broken)) }.allSupertypes)
        assertEquals(broken, linkedSupertypes(listOf(broken)))
        assertEquals(listOf(List::class, Any::class), linkedSuperclasses(listOf(compiled)))
        val stale = listOf(listOf(edge) + compiled)
        val latest = listOf(edge, typeOf<Any>())
        assertEquals(latest, linkedSupertypes(stale))
        assertEquals(listOf(ProjectionOwner::class, Any::class), linkedSuperclasses(stale))
        val imported = buildMetadata { allSupertypes(stale); allSuperclasses(listOf(String::class)) }
        assertEquals(listOf(ProjectionOwner::class, Any::class), imported.allSuperclasses)
        val replaced = buildMetadata { allSupertypes(stale); supertypes(listOf(edge)) }
        assertNull(replaced.inheritedTypes)
        assertNull(replaced.allSupertypes)
    }

    @Test fun projectedCollectionsMustRespectTheOwnersOwnParameterDeclarations() {
        checkRelation(false, typeOf<Sequence<Any>>(), projection(Sequence::class, KTypeProjection.contravariant(typeOf<String>())))
        checkRelation(false, typeOf<Comparable<String>>(), projection(Comparable::class, KTypeProjection.covariant(typeOf<Any>())))
        checkRelation(true, typeOf<ArrayList<String>>(), typeOf<java.util.AbstractList<String>>())
        checkRelation(true, typeOf<ArrayDeque<String>>(), typeOf<MutableCollection<String>>())
        checkRelation(false, typeOf<ArrayDeque<String>>(), typeOf<ArrayDeque<CharSequence>>())
        checkRelation(false, typeOf<AbstractMutableList<String>>(), typeOf<AbstractMutableList<CharSequence>>())
        checkRelation(false, typeOf<HashSet<String>>(), typeOf<HashSet<Any>>())
        checkRelation(true, typeOf<AbstractMap<String, String>>(), typeOf<AbstractMap<String, Any>>())
        checkRelation(false, typeOf<AbstractMap<String, String>>(), typeOf<AbstractMap<CharSequence, Any>>())
        checkRelation(false, typeOf<ArrayList<Int>>(), typeOf<MutableList<Number>>())
        checkRelation(true, typeOf<ArrayList<Int>>(), typeOf<List<Number>>())
        assertNull(resolveSubtype(typeOf<List<Nothing>>().arguments.single().type!!, projection(null)))
    }

    private fun checkRelation(expected: Boolean, from: KType, to: KType) {
        assertEquals(expected, resolveSubtype(from, to), "$from <: $to")
    }

    @Test fun projectedTokensPreserveMutableIteratorAndEntryViewsUnderNullability() {
        val pairs = listOf(
            typeOf<MutableIterable<Int>>() to typeOf<MutableIterable<Int>?>(),
            typeOf<MutableIterator<Int>>() to typeOf<MutableIterator<Int>?>(),
            typeOf<MutableListIterator<Int>>() to typeOf<MutableListIterator<Int>?>(),
            typeOf<MutableMap.MutableEntry<String, Int>>() to typeOf<MutableMap.MutableEntry<String, Int>?>(),
            typeOf<Map.Entry<String, Int>>() to typeOf<Map.Entry<String, Int>?>(),
        )
        for ((required, optional) in pairs) {
            assertEquals(optional, required.asNullable())
            assertSame(optional, optional.asNullable())
        }
    }

    @Test fun anUnresolvedClassifierOrForeignCollectionViewStopsSubstitution() {
        val builder = MetadataBuilder()
        builder.declare(ProjectionOwner::class, "Item", KVariance.INVARIANT)
        val parameter = builder.parameterType(0, false).classifier as KTypeParameter
        val binding = mapOf(parameter to text)
        val missing = projection(null)
        assertSame(missing, missing.project(emptyMap()))
        assertNull(missing.project(binding))
        assertNull(projection(List::class, int).project(binding))
        assertNull(projection(List::class, KTypeProjection.invariant(missing)).projectArguments(binding))
        val scalar = projection(String::class)
        assertSame(scalar, scalar.project(binding))
    }

    @Test fun anUnindexedInvariantClassStillAcceptsTheSameArgumentsWhenOnlyNullabilityChanges() {
        checkRelation(true, typeOf<ProjectionOwner<Int>>(), typeOf<ProjectionOwner<Int>?>())
        assertNull(resolveSubtype(typeOf<ProjectionOwner<Int>>(), typeOf<ProjectionOwner<Number>?>()))
        assertNull(resolveSubtype(projection(null), typeOf<Nothing?>()))
    }
}
