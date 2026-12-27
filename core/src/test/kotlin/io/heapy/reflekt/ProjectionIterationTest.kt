package io.heapy.reflekt

import io.heapy.reflekt.types.resolveSubtype
import kotlin.reflect.KType
import kotlin.reflect.KTypeProjection
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals

class ProjectionIterationTest {
    @Test fun knownEmptyTargetArgumentsDoNotOpenAnIterator() {
        var emptinessChecks = 0
        val arguments = object : List<KTypeProjection> by emptyList() {
            override fun isEmpty() = true.also { emptinessChecks++ }
            override fun iterator(): Iterator<KTypeProjection> = error("unnecessary projection traversal")
        }
        val target = object : KType by typeOf<Any>() {
            override val arguments = arguments
        }

        assertEquals(true, resolveSubtype(typeOf<String>(), target))
        assertEquals(1, emptinessChecks)
    }
}
