package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import kotlin.reflect.typeOf
import kotlin.test.*

class TripleDispatchTest {
    private class Row(val base: Int) {
        fun total(first: Int, second: Int?): Int? = second?.let { base + first - it }
    }

    private class Body : TripleInvoker {
        var arrays = 0
        var calls = 0

        override fun invoke(args: Arguments): Any? {
            arrays++
            return super.invoke(args)
        }

        override fun invokeTriple(first: Any?, second: Any?, third: Any?): Int? {
            val value = intArgument(second)
            calls++
            return (first as Row).total(value, third as Int?)
        }
    }

    private fun publish(flags: Int, body: (Arguments) -> Any?) = buildMetadata {
        add(Row::total, typeOf<(Row, Int, Int?) -> Int?>(), FUNCTION_DECLARED or flags, emptyList(), body)
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("first", PARAMETER_VALUE)
        plainParameter("second", PARAMETER_VALUE)
    }.functions.getValue(Row::total)

    @Test fun onlyCheckedTriplesReceiveBoundSlotsDirectly() {
        for (flags in listOf(0, FUNCTION_CHECKED_BODY)) {
            val body = Body()
            val method = publish(flags, body)
            val row = Row(40)
            val (owner, first, second) = method.parameters
            assertEquals(42, method.call(row, 5.toByte(), 3))
            assertEquals(43, method.callBy(mapOf(second to 1, owner to row, first to 4.toShort())))
            val bound = BoundFunction(method, row)
            assertNull(bound.call(3, null))
            assertEquals(44, bound.callBy(bound.parameters.zip(listOf(6, 2)).toMap()))
            assertFailsWith<IllegalArgumentException> { method.call(row, 2) }
            assertFailsWith<IllegalArgumentException> { bound.call(1, 2, 3) }
            assertEquals(4, body.calls)
            assertEquals(if (flags == 0) 4 else 0, body.arrays)
        }
    }

    @Test fun checkedArrayBodiesStillReceiveAllThreeArguments() {
        val row = Row(1)
        val method = publish(FUNCTION_CHECKED_BODY) { args ->
            assertEquals(listOf(row, 3, null), args.toList())
            row.total(3, null)
        }
        assertNull(method.call(row, 3, null))
    }
}
