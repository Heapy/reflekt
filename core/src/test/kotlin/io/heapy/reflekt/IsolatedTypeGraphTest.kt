package io.heapy.reflekt

import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.types.graph.TypeLookup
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
