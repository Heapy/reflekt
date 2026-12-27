package io.heapy.reflekt

import io.heapy.reflekt.runtime.*
import kotlin.reflect.*
import kotlin.test.*

@OptIn(ExperimentalContextParameters::class)
class ParameterLookupTest {
    private class Mirror(vararg rows: Pair<KParameter.Kind, String?>) : KCallable<Int> by String::length {
        val reads = mutableListOf<String>()
        val failure = IllegalStateException("parameter read")
        var failAt: String? = null

        private fun <T> read(field: String, value: T): T {
            reads.add(field)
            if (field == failAt) throw failure
            return value
        }

        val slots = rows.mapIndexed { position, row ->
            object : KParameter {
                override val index = position
                override val kind get() = read("kind$index", row.first)
                override val name get() = read("name$index", row.second)
                override val isVararg = false
                override val isOptional = false
                override val annotations = emptyList<Annotation>()
                override val type get() = typeOf<Any?>()
            }
        }
        override val parameters get() = read("parameters", slots)
    }

    @Test fun ambiguousQueriesStopAtTheSecondMatchAndOnlyReadTheRequestedField() {
        val mirror = Mirror(KParameter.Kind.INSTANCE to "duplicate", KParameter.Kind.VALUE to null,
            KParameter.Kind.INSTANCE to "duplicate", KParameter.Kind.VALUE to "tail")
        mirror.failAt = "kind3"
        assertNull(indexedInstanceParameter(mirror))
        assertEquals(listOf("parameters", "kind0", "kind1", "kind2"), mirror.reads)
        mirror.reads.clear()
        mirror.failAt = "name3"
        assertNull(indexedFindParameterByName(mirror, "duplicate"))
        assertEquals(listOf("parameters", "name0", "name1", "name2"), mirror.reads)
        mirror.reads.clear()
        assertSame(mirror.failure, assertFailsWith<IllegalStateException> {
            indexedFindParameterByName(mirror, "missing")
        })
        assertEquals(listOf("parameters", "name0", "name1", "name2", "name3"), mirror.reads)
    }

    @Test fun parameterQueriesPreserveIdentityAndDeclarationOrder() {
        val mirror = Mirror(KParameter.Kind.VALUE to "x", KParameter.Kind.CONTEXT to "scope",
            KParameter.Kind.EXTENSION_RECEIVER to null, KParameter.Kind.VALUE to "y")
        val slots = mirror.slots
        assertSame(slots[2], indexedExtensionReceiverParameter(mirror))
        assertSame(slots[1], indexedFindParameterByName(mirror, "scope"))
        assertNull(indexedInstanceParameter(mirror))
        assertNull(indexedFindParameterByName(mirror, "missing"))
        assertEquals(listOf(slots[1]), indexedContextParameters(mirror))
        assertEquals(listOf(slots[0], slots[3]), indexedValueParameters(mirror))
        assertEquals(6, mirror.reads.count { it == "parameters" })
    }
}
