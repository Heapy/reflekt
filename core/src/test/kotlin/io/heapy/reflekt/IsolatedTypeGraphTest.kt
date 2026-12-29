package io.heapy.reflekt

import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.types.customSupertypes
import io.heapy.reflekt.types.graph.TypeLookup
import io.heapy.reflekt.types.graph.expandCustomParents
import io.heapy.reflekt.types.graph.resolveSubtype
import kotlin.reflect.*
import kotlin.test.*

class IsolatedTypeGraphTest {
    private interface Producer<out T>
    private interface Forward<T> : Producer<List<T>>
    private class Child : Forward<String>

    private fun graph(variance: KVariance): TypeLookup {
        val declarations = mapOf(
            Child::class to buildMetadata {
                typeParameters(emptyList())
                supertypes(listOf(typeOf<Forward<String>>()))
            },
            Forward::class to buildMetadata {
                declare(Forward::class, "T", KVariance.INVARIANT)
                val slot = KTypeProjection.invariant(parameterType(0, false))
                val nested = classType(List::class, false, false, slot)
                supertypes(listOf(classType(Producer::class, false, false, KTypeProjection.invariant(nested))))
            },
            Producer::class to buildMetadata {
                declare(Producer::class, "T", variance)
                supertypes(listOf(typeOf<Any>()))
            },
        )
        return declarations::get
    }

    private open class Mirror(vararg parents: KType) : KClass<Child> by Child::class {
        override val supertypes = parents.toList()
        override fun hashCode(): Int = error("Unexpected class hash")
        override fun equals(other: Any?): Boolean = error("Unexpected class equality")
    }

    private class Edge(
        override val classifier: KClassifier?,
        override val arguments: List<KTypeProjection> = emptyList(),
    ) : KType by typeOf<Any>()

    @Test fun customParentsProjectIndexedAncestorsWithoutLosingTheirOrder() {
        val indexed = graph(KVariance.OUT)
        val child = typeOf<Child>()
        val edge = typeOf<Forward<String>>()
        val root = Mirror(child, edge, typeOf<Any>())
        val seen = mutableListOf<KClass<*>>()
        val lookup: TypeLookup = { seen.add(it); indexed(it) }
        val result = with(lookup) { expandCustomParents(root) }
        assertEquals(listOf(child, edge, typeOf<Producer<List<String>>>(), typeOf<Any>()), result)
        assertSame(child, result!!.first())
        assertEquals(listOf<KClass<*>>(Child::class, Forward::class, Producer::class), seen)
        val incomplete: TypeLookup = { if (it == Producer::class) null else indexed(it) }
        assertNull(with(incomplete) { expandCustomParents(root) })
        assertNull(with(incomplete) { expandCustomParents(Mirror(edge)) })
    }

    @Test fun genericCustomEdgesBindTheSuppliedParametersBeforeContinuingIntoTheIndex() {
        val indexed = graph(KVariance.OUT)
        val metadata = requireNotNull(indexed(Forward::class))
        val parent = object : Mirror() {
            override val typeParameters = requireNotNull(metadata.typeParameters)
            override val supertypes = requireNotNull(metadata.supertypes)
        }
        val argument = KTypeProjection.invariant(typeOf<String>())
        val edge = Edge(parent, listOf(argument))
        with(indexed) {
            assertEquals(
                listOf(edge, typeOf<Producer<List<String>>>(), typeOf<Any>()),
                expandCustomParents(Mirror(edge)),
            )
            assertNull(expandCustomParents(Mirror(Edge(parent, listOf(argument, argument)))))
        }
    }

    @Test fun customEdgesKeepTheirIdentityAndMayFormADiamondOrCycle() {
        val edges = mutableListOf<KType>()
        val shared = Edge(object : Mirror() { override val supertypes get() = edges })
        val left = Edge(Mirror(shared))
        val right = Edge(Mirror(shared))
        edges += left
        val root = Mirror(left, right, left)
        assertEquals(listOf(left, shared, right), customSupertypes(root))
        edges.clear()
        edges += typeOf<Any>()
        assertEquals(listOf(left, shared, typeOf<Any>(), right), customSupertypes(root))
        assertEquals(emptyList(), customSupertypes(Mirror()))
    }

    @Test fun aMissingGenericParentInvalidatesTheEntireCustomHierarchy() {
        val indexed = graph(KVariance.OUT)
        val parameters = requireNotNull(indexed(Forward::class)?.typeParameters)
        val unresolved = Edge(parameters.single())
        val parent = object : Mirror(typeOf<Child>(), unresolved) {
            override val typeParameters = parameters
        }
        with(indexed) {
            val concrete = Edge(parent, listOf(KTypeProjection.invariant(typeOf<Any>())))
            assertEquals(
                listOf(concrete, typeOf<Child>(), typeOf<Forward<String>>(), typeOf<Producer<List<String>>>(), typeOf<Any>()),
                expandCustomParents(Mirror(concrete)),
            )
            val star = Edge(parent, listOf(KTypeProjection.STAR))
            assertNull(expandCustomParents(Mirror(typeOf<Any>(), star)))
        }
    }

    @Test fun malformedParentsCannotPublishAPartialHierarchy() {
        val argument = listOf(KTypeProjection.invariant(typeOf<Int>()))
        assertNull(customSupertypes(Mirror(typeOf<Any>(), Edge(null))))
        assertNull(customSupertypes(Mirror(Edge(Any::class, argument))))
        assertNull(customSupertypes(Mirror(Edge(Child::class))))
        val unstable = object : Mirror() {
            var reads = 0
            override val supertypes: List<KType> get() {
                check(++reads <= 2)
                return listOf(Edge(this))
            }
        }
        assertNull(customSupertypes(unstable))
        assertEquals(2, unstable.reads)
    }

    @Test fun varianceAndInheritedArgumentsBelongToTheSuppliedGraph() {
        val covariant = graph(KVariance.OUT)
        val invariant = graph(KVariance.INVARIANT)
        val absent: TypeLookup = { null }
        val parent = typeOf<Producer<List<Any>>>()
        for (start in listOf(typeOf<Child>(), typeOf<Forward<String>>(), typeOf<Producer<List<String>>>())) {
            assertEquals(true, with(covariant) { resolveSubtype(start, parent) }, start.toString())
            assertEquals(false, with(invariant) { resolveSubtype(start, parent) }, start.toString())
            assertNull(with(absent) { resolveSubtype(start, parent) }, start.toString())
            assertEquals(true, with(covariant) { resolveSubtype(start, parent) }, start.toString())
        }
    }

    @Test fun changingTheLookupCannotChangeBuiltinRelationsOrRetainFailedQueries() {
        val calls = mutableListOf<KClass<*>>()
        val retry = graph(KVariance.OUT)
        val failing: TypeLookup = {
            calls.add(it)
            if (calls.size == 1) error("lookup") else retry(it)
        }
        with(failing) {
            assertEquals(true, resolveSubtype(typeOf<List<String>>(), typeOf<List<Any>>()))
            assertTrue(calls.isEmpty())
            val source = typeOf<Child>()
            val target = typeOf<Producer<List<Any>>>()
            assertEquals("lookup", assertFailsWith<IllegalStateException> { resolveSubtype(source, target) }.message)
            assertEquals(true, resolveSubtype(source, target))
            assertEquals(listOf<KClass<*>>(Child::class, Child::class), calls.take(2))
        }
    }
}
