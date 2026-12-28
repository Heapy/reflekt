package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import kotlin.reflect.typeOf
import kotlin.test.*

class CapturedArgumentsTest {
    private class Handler {
        var defaults = 0
        var calls = 0
        fun render(prefix: String, label: String? = "d${++defaults}", value: Int, suffix: String): String {
            calls++
            return "$prefix$label:$value$suffix"
        }
    }

    private fun capture(owner: Handler): BoundFunction {
        val fn = buildMetadata {
            val signature = typeOf<(Handler, String, String?, Int, String) -> String>()
            add(Handler::render, signature, FUNCTION_PUBLIC, emptyList()) { args ->
                val receiver = args[0] as Handler
                val prefix = args[1] as String
                val value = intArgument(args[3])
                val suffix = args[4] as String
                if (isOmitted(args[2])) receiver.render(prefix, value = value, suffix = suffix)
                else receiver.render(prefix, args[2] as String?, value, suffix)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("prefix", PARAMETER_CONTEXT)
            plainParameter("label", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            plainParameter("value", PARAMETER_VALUE)
            plainParameter("suffix", PARAMETER_VALUE)
        }.functions.getValue(Handler::render)
        return BoundFunction(fn, owner, arrayOf(">"), identity = owner, guard = null)
    }

    @Test fun explicitNullAndOmissionStayDistinctAfterCapturingTwoSlots() {
        val owner = Handler()
        val fn = capture(owner)
        val (label, value, suffix) = fn.parameters
        val supplied = mapOf(suffix to "!", value to 2.toByte())
        assertEquals(">null:2!", fn.callBy(supplied + (label to null)))
        assertEquals(0, owner.defaults)
        val keys = listOf("label", "value", "suffix")
        val adapter = mapOf("suffix" to "!", "value" to 3.toShort())
        assertEquals(">null:3!", fn.dispatchBy(adapter + ("label" to null), keys, null, false))
        assertEquals(">d1:3!", fn.dispatchBy(adapter, keys, null, false))
        assertEquals(">d2:2!", fn.callBy(supplied))
        assertEquals(2, owner.defaults)
        assertEquals(4, owner.calls)
    }

    @Test fun aThrowingMapOrMissingRequiredKeyStopsBeforeTheNextSlotAndBeforeDefaults() {
        val owner = Handler()
        val fn = capture(owner)
        val keys = listOf("label", "value", "suffix")
        val supplied = mutableMapOf<String, Any?>("suffix" to "!", "value" to 4)
        val reads = mutableListOf<String>()
        val failure = IllegalStateException("map")
        var abortAt = ""
        fun probe(action: String) {
            reads += action
            if (action == abortAt) throw failure
        }
        val observing = object : Map<String, Any?> by supplied {
            override fun containsKey(key: String) = supplied.containsKey(key).also { probe("has $key") }
            override fun get(key: String) = supplied[key].also { probe("get $key") }
        }
        val expected = listOf("has label", "has value", "get value", "has suffix", "get suffix")
        for ((i, action) in expected.withIndex()) {
            abortAt = action
            reads.clear()
            assertSame(failure, assertFailsWith<IllegalStateException> { fn.dispatchBy(observing, keys, null, true) })
            assertEquals(expected.take(i + 1), reads)
        }
        reads.clear()
        supplied.remove("value")
        assertFailsWith<IllegalArgumentException> { fn.dispatchBy(observing, keys, null, true) }
        assertEquals(expected.take(2), reads)
        assertEquals(0, owner.defaults)
        assertEquals(0, owner.calls)
    }
}
