package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.typeOf
import kotlin.test.*

class ClassMethodBodyTest {
    private open class Writer {
        fun write(a: Int = 1, b: Int = a + 1, c: Int = b + 1, d: Int = c + 1) = a + b + c + d
    }
    private class Child : Writer()

    private fun method(flags: Int, body: (Arguments) -> Any?) = buildMetadata {
        add(Writer::write, typeOf<(Writer, Int, Int, Int, Int) -> Int>(), flags, emptyList(), body)
        plainParameter(null, PARAMETER_INSTANCE)
        for (name in listOf("a", "b", "c", "d")) plainParameter(name, PARAMETER_VALUE or PARAMETER_OPTIONAL)
    }.functions.getValue(Writer::write)

    @Test fun inheritedDefaultsReturnTheChosenBodyResultWithOmissionsInPlace() {
        val visited = mutableListOf<String>()
        fun target(name: String) = method(FUNCTION_DELEGATED_DEFAULTS) { args ->
            visited += name
            assertTrue(isOmitted(args[2]))
            assertTrue(isOmitted(args[4]))
            (args[0] as Writer).write(a = args[1] as Int, c = args[3] as Int)
        }
        val body = ClassMethodBody(Child::class.java, target("logical"), target("physical"))
        val call = method(FUNCTION_CHECKED_BODY, body)
        val p = call.parameters
        for (receiver in listOf(Child(), Writer())) {
            val result = call.callBy(mapOf(p[0] to receiver, p[1] to 4, p[3] to 7))
            assertEquals(receiver.write(4, c = 7), result)
        }
        assertEquals(listOf("logical", "physical"), visited)
    }

    @Test fun eachCallWrapsATargetFailureOnceEvenWhenOnlyOneParentDelegatesDefaults() {
        val logicalFailure = IllegalStateException("logical")
        val physicalFailure = IllegalStateException("physical")
        for (delegated in listOf(true, false)) {
            fun target(parent: Boolean, cause: Throwable) =
                method(if (parent) FUNCTION_DELEGATED_DEFAULTS else 0) { args ->
                    if (parent && args.any(::isOmitted)) throw InvocationTargetException(cause)
                    throw cause
                }
            val body = ClassMethodBody(Child::class.java,
                target(delegated, logicalFailure), target(!delegated, physicalFailure))
            val call = method(FUNCTION_CHECKED_BODY, body)
            for ((receiver, expected) in listOf(Child() to logicalFailure, Writer() to physicalFailure)) {
                val args = listOf(receiver, 1, 2, 3, 4)
                val positional = assertFailsWith<InvocationTargetException> { call.call(*args.toTypedArray()) }
                assertSame(expected, positional.cause)
                val supplied = call.parameters.zip(args).toMap()
                for (key in listOf(null) + call.parameters.drop(1)) {
                    val named = if (key == null) supplied else supplied - key
                    val failure = assertFailsWith<InvocationTargetException> { call.callBy(named) }
                    assertSame(expected, failure.cause)
                }
            }
        }
    }
}
