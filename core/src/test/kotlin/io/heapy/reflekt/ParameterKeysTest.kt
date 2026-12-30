package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.test.*

class ParameterKeysTest {
    private class Owner(var field: String) {
        fun write(value: String) { field = value }
    }

    private val method = buildMetadata {
        add(Owner::write, typeOf<(Owner, String) -> Unit>(), FUNCTION_PUBLIC, emptyList()) { args ->
            (args[0] as Owner).write(args[1] as String)
        }
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("value", PARAMETER_VALUE)
    }.functions.getValue(Owner::write)
    private val slots = method.slots

    private fun reference(mirror: () -> KCallable<*>) = object : CallableReference() {
        override fun computeReflected(): KCallable<*> = mirror()
    }

    private fun keys(inputs: List<KParameter>) = reference {
        object : KCallable<Any?> by method { override val parameters = inputs }
    }

    @Test fun exposedKeysAreAnImmutableSnapshotAndDoNotReplaceTheBinderSlots() {
        val foreign = slots.map { object : KParameter by it {} }.toMutableList()
        val published = ParameterKeys.of(keys(foreign), slots, FUNCTION_PUBLIC)
        val owner = Owner("first")
        val supplied = mapOf<KParameter, Any?>(foreign.first() to owner, foreign.last() to "next")
        assertSame(foreign.first(), published.first())
        assertSame(foreign.last(), published.last())
        foreign.clear()
        assertFails { (published as MutableList<*>).clear() }
        method.dispatchBy<KParameter>(supplied, published, null, true)
        assertEquals("next", owner.field)
        assertSame(slots, method.slots)
        assertFailsWith<IllegalArgumentException> { method.callBy(supplied) }
    }

    @Test fun foreignListsMustIdentifyEverySlotInOrder() {
        val first = slots.first()
        val last = slots.last()
        val wrongKind = object : KParameter by last { override val kind = first.kind }
        val wrongIndex = object : KParameter by last { override val index = first.index }
        for (invalid in listOf(listOf(first), slots + last, listOf(first, wrongKind), listOf(first, wrongIndex))) {
            assertSame(slots, ParameterKeys.of(keys(invalid), slots, 0))
        }
        assertSame(slots, ParameterKeys.of(method, slots, 0))
        assertSame(slots, ParameterKeys.of(Owner::write, slots, 0))
        assertSame(slots, ParameterKeys.of(null, slots, 0))
        assertTrue(ParameterKeys.of(reference { error("empty") }, emptyList(), 0).isEmpty())
    }

    @Test fun unresolvedBoundsLeaveAnIndexedDeclarationUsable() {
        val invalid = reference { throw UninitializedPropertyAccessException("upperBounds") }
        val owner = Owner("start")
        val keys = ParameterKeys.of(invalid, slots, 0)
        method.callBy(mapOf(keys.first() to owner, keys.last() to "finish"))
        assertEquals("finish", owner.field)
        val failure = IllegalStateException("mirror")
        assertSame(failure, assertFails { ParameterKeys.of(reference { throw failure }, slots, 0) })
    }

    @Test fun settersUseTheirOwnKeysUnlessThePrivateWriterHasNoMethod() {
        val foreign = slots.map { object : KParameter by it {} }
        val writer = object : KMutableProperty.Setter<String>, KFunction<Unit> by Owner::write {
            override val property get() = Owner::field
            override val parameters = foreign
        }
        val handle = reference {
            object : KMutableProperty<String> by Owner::field { override val setter = writer }
        }
        val field = FUNCTION_SETTER or FUNCTION_PRIVATE
        assertSame(slots, ParameterKeys.of(reference { error("no setter") }, slots, field))
        for (bits in listOf(FUNCTION_SETTER, FUNCTION_SETTER or FUNCTION_PROTECTED, field or FUNCTION_SETTER_METHOD)) {
            assertEquals<List<KParameter>>(foreign, ParameterKeys.of(handle, slots, bits))
        }
    }
}
