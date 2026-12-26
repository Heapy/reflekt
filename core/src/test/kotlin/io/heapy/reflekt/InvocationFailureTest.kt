package io.heapy.reflekt

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.invocation.BoundFunction
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.typeOf
import kotlin.test.*

class InvocationFailureTest {
    private class Target(val failure: Throwable) {
        var calls = 0
        fun fail(input: Int = 0): Int {
            calls++
            throw failure
        }
    }

    private val metadata = buildMetadata {
        add(Target::fail, typeOf<(Target, Int) -> Int>(), FunctionModifiers.PRIVATE, emptyList()) { args ->
            val owner = args[0] as Target
            if (isArgumentOmitted(args, 1)) owner.fail() else owner.fail(intArgument(args[1]))
        }
        parameter(null, ParameterModifiers.INSTANCE, emptyList())
        parameter("input", ParameterModifiers.VALUE or ParameterModifiers.OPTIONAL, emptyList())
    }
    private val declaration = metadata.functions.getValue(Target::fail)

    @Test fun omissionUsesIdentityAndNeverRunsUserEquality() {
        val hostile = object {
            override fun equals(other: Any?) = error("user equals")
            override fun hashCode() = error("user hash")
        }
        val args = arrayOf(hostile, null, omittedArgument)
        assertFalse(isArgumentOmitted(args, 0))
        assertFalse(isArgumentOmitted(args, 1))
        assertTrue(isArgumentOmitted(args, 2))
    }

    @Test fun synchronousTargetFailuresAreWrappedOnceAndRetainTheOriginalCause() {
        for (error in listOf(
            NullPointerException(), ClassCastException(), IllegalArgumentException(),
            InvocationTargetException(IllegalStateException()), AssertionError(),
        )) {
            val target = Target(error)
            val bound = BoundFunction(declaration, target)
            val positional = assertFailsWith<InvocationTargetException> { bound.call(1.toShort()) }
            assertSame(error, positional.targetException)
            assertEquals(1, target.calls)
            val named = assertFailsWith<InvocationTargetException> { bound.callBy(emptyMap()) }
            assertSame(error, named.cause)
            assertEquals(2, target.calls)
        }
    }

    @Test fun accessAndArgumentErrorsAreOutsideTheTarget() {
        val target = Target(IllegalStateException())
        val restricted = metadata.expose(Target::fail)
        assertFailsWith<IllegalAccessException> { restricted.call(target, 1) }
        setIndexedAccessible(restricted, true)
        assertFailsWith<IllegalArgumentException> { restricted.call(target) }
        assertFailsWith<IllegalArgumentException> { restricted.call(target, 1L) }
        assertFailsWith<IllegalArgumentException> { restricted.call(target, null) }
        assertFailsWith<IllegalArgumentException> { restricted.call("wrong", 1) }
        assertFailsWith<NullPointerException> { restricted.call(null, 1) }
        assertEquals(0, target.calls)
        assertSame(target.failure, assertFailsWith<InvocationTargetException> { restricted.call(target, 1) }.cause)
        assertEquals(1, target.calls)
    }

    @Test fun virtualMachineAndLinkageErrorsAreNeverTranslated() {
        for (error in listOf(LinkageError(), object : VirtualMachineError() {})) {
            val target = Target(error)
            assertSame(error, assertFailsWith<Error> { declaration.call(target, 1) })
            assertEquals(1, target.calls)
        }
    }
}
