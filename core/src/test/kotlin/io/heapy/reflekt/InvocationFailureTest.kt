package io.heapy.reflekt

import io.heapy.reflekt.model.*
import io.heapy.reflekt.access.expose
import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.intArgument
import io.heapy.reflekt.invocation.isOmitted
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.invocation.IndexedInvoker
import io.heapy.reflekt.resolution.setIndexedAccessible
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KParameter
import kotlin.reflect.typeOf
import kotlin.test.*

class InvocationFailureTest {
    private open class Base(val cause: Throwable) {
        open fun read(value: Int = 1): Int = throw cause
    }

    private class Child : Base(IllegalArgumentException()) {
        override fun read(value: Int): Int = throw cause
    }

    @Test fun inheritedAnyUsesTheVisibleOwnerOnlyForMetadata() {
        val function = buildMetadata {
            addAnyMethod(Child::class, "toString", FUNCTION_PUBLIC)
        }.functions.values.single()
        val parameter = function.parameters.single()
        assertEquals(Child::class, parameter.type.classifier)
        assertEquals("text", function.call("text"))
        assertFailsWith<NullPointerException> { function.call(null) }
        val failure = ClassCastException()
        var calls = 0
        val target = object {
            override fun toString(): String { calls++; throw failure }
        }
        val error = assertFailsWith<InvocationTargetException> { function.callBy(mapOf(parameter to target)) }
        assertSame(failure, error.cause)
        assertEquals(1, calls)
    }

    private val parent = buildMetadata {
        add(Base::read, typeOf<(Base, Int) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args ->
            (args[0] as Base).read()
        }
        parameter(null, PARAMETER_INSTANCE, emptyList())
        parameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
    }.functions.getValue(Base::read)

    private fun overriddenMethod() = buildMetadata {
        val flags = FUNCTION_PUBLIC or FUNCTION_DELEGATED_DEFAULTS
        add(Child::read, typeOf<(Child, Int) -> Int>(), flags, emptyList()) { args ->
            if (isOmitted(args[1])) parent.dispatch(args, null) else (args[0] as Child).read(args[1] as Int)
        }
        erasedParameter(null, PARAMETER_INSTANCE, emptyList(), null, Base::class)
        parameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL or PARAMETER_OVERRIDE_DEFAULT, emptyList())
    }.functions.getValue(Child::read)

    @Test fun inheritedDefaultsFollowTheCallerPolicyAtTheFirstOmission() {
        val target = Child()
        val method = overriddenMethod()
        for (fn in listOf(method, BoundFunction(method, target))) {
            val inputs = fn.parameters.dropLast(1).associateWith { target }
            val error = assertFailsWith<InvocationTargetException> { fn.callBy(inputs) }
            assertSame(target.cause, error.cause)
            val named = inputs + (fn.parameters.last() to 2)
            assertSame(target.cause, assertFailsWith<InvocationTargetException> { fn.callBy(named) }.cause)
            val keys = fn.parameters.indices.toList()
            val reads = mutableListOf<Int>()
            val supplied = keys.dropLast(1).associateWith { target }
            val arguments = object : Map<Int, Any?> by supplied {
                override fun containsKey(key: Int): Boolean {
                    reads += key
                    return key in supplied
                }
            }
            assertFailsWith<IllegalArgumentException> {
                fn.dispatchBy(arguments, keys, null, useOverrideDefaults = false)
            }
            assertEquals(keys, reads)
        }
    }

    @Test fun anOverrideAndItsDefaultStubCanHaveDifferentReceiverTypes() {
        val function = overriddenMethod()
        val receiver = function.parameters.first()
        val base = Base(ClassCastException())
        assertEquals(Child::class, receiver.type.classifier)
        assertFailsWith<IllegalArgumentException> { function.call(base, 1) }
        val error = assertFailsWith<InvocationTargetException> { function.callBy(mapOf(receiver to base)) }
        assertSame(base.cause, error.cause)
        assertFailsWith<IllegalArgumentException> { function.callBy(mapOf(receiver to "bad")) }
    }

    @Test fun borrowedArraysKeepTheOriginalArgumentsThroughAThrowAtEveryArity() {
        val references = listOf(Target::zero, Target::fail, Target::two, Target::three, Target::four)
        val signatures = listOf(
            typeOf<(Target) -> Int>(), typeOf<(Target, Int) -> Int>(),
            typeOf<(Target, Int, Int) -> Int>(), typeOf<(Target, Int, Int, Int) -> Int>(),
            typeOf<(Target, Int, Int, Int, Int) -> Int>(),
        )
        for (size in references.indices) {
            val fn = buildMetadata {
                add(references[size], signatures[size], FUNCTION_PUBLIC, emptyList()) { args ->
                    val owner = args[0] as Target
                    for (i in 1 until args.size) intArgument(args[i])
                    owner.fail()
                }
                parameter(null, PARAMETER_INSTANCE, emptyList())
                repeat(size) { parameter("p$it", PARAMETER_VALUE, emptyList()) }
            }.functions.values.single()
            for (cause in listOf(NullPointerException(), IllegalArgumentException(), ClassCastException())) {
                val receiver = Target(cause)
                val args = Array<Any?>(size + 1) { if (it == 0) receiver else it.toShort() }
                receiver.borrowed = args
                if (size != 0) {
                    args[size] = null
                    assertFailsWith<IllegalArgumentException> { fn.dispatch(args, null) }
                    assertEquals(0, receiver.calls)
                    args[size] = size
                }
                val failure = assertFailsWith<InvocationTargetException> { fn.dispatch(args, null) }
                assertSame(cause, failure.cause)
                assertEquals(1, receiver.calls)
                assertTrue(args.all { it == null })
            }
        }
    }

    @Test fun borrowedReceiverAndDistinctPrimitivesKeepTheirOriginalSlots() {
        val fn = buildMetadata {
            add(Target::mixed, typeOf<(Target, Boolean, Char) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args ->
                (args[0] as Target).mixed(args[1] as Boolean, args[2] as Char)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("enabled", PARAMETER_VALUE)
            plainParameter("letter", PARAMETER_VALUE)
        }.functions.getValue(Target::mixed)
        val failure = IllegalArgumentException("body")
        val receiver = Target(failure)
        val args = arrayOf<Any?>(receiver, true, 'a')
        receiver.borrowed = args
        assertFailsWith<IllegalArgumentException> { fn.dispatch(arrayOf(receiver, 'a', true), null) }
        assertEquals(0, receiver.calls)
        val thrown = assertFailsWith<InvocationTargetException> { fn.dispatch(args, null) }
        assertSame(failure, thrown.cause)
        assertEquals(1, receiver.calls)
        assertTrue(args.all { it == null })
    }

    private class Target(val failure: Throwable) {
        fun mixed(enabled: Boolean, letter: Char) = fail(if (enabled) letter.code else 0)
        fun zero() = fail()
        fun two(a: Int, b: Int) = fail(a + b)
        fun three(a: Int, b: Int, c: Int) = fail(a + b + c)
        fun four(a: Int, b: Int, c: Int, d: Int) = fail(a + b + c + d)
        var calls = 0
        var borrowed: Array<Any?>? = null
        fun fail(input: Int = 0): Int {
            calls++
            borrowed?.fill(null)
            throw failure
        }
    }

    private val metadata = buildMetadata {
        add(Target::fail, typeOf<(Target, Int) -> Int>(), FUNCTION_PRIVATE, emptyList()) { args ->
            val owner = args[0] as Target
            if (isOmitted(args[1])) owner.fail() else owner.fail(intArgument(args[1]))
        }
        parameter(null, PARAMETER_INSTANCE, emptyList())
        parameter("input", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
    }
    private val declaration = metadata.functions.getValue(Target::fail)

    @Test fun clearingTheCallerArrayCannotHideATargetFailure() {
        val handle = metadata.expose(Target::fail)
        setIndexedAccessible(handle, true)
        for (fn in listOf(declaration, indexedCallable(handle) as IndexedInvoker)) {
            val target = Target(IllegalArgumentException("target"))
            val args = arrayOf<Any?>(target, 1)
            target.borrowed = args
            assertFailsWith<IllegalArgumentException> { fn.dispatch(arrayOf(target, "bad"), null) }
            assertEquals(0, target.calls)
            val error = assertFailsWith<InvocationTargetException> { fn.dispatch(args, null) }
            assertSame(target.failure, error.cause)
            assertEquals(1, target.calls)
            assertContentEquals(arrayOfNulls<Any>(2), args)
        }
    }

    @Test fun omissionUsesIdentityAndNeverRunsUserEquality() {
        val hostile = object {
            override fun equals(other: Any?): Boolean = error("user equals")
            override fun hashCode(): Int = error("user hash")
        }
        assertFalse(isOmitted(hostile))
        assertFalse(isOmitted(null))
        val function = buildMetadata {
            add(Base::read, typeOf<(Base, Int) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args ->
                if (isOmitted(args[1])) 1 else args[1] as Int
            }
            parameter(null, PARAMETER_INSTANCE, emptyList())
            parameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
        }.functions.values.single()
        val (receiver, value) = function.parameters
        val instance = Child()
        assertEquals(1, function.callBy(mapOf(receiver to instance)))
        assertEquals(2, function.callBy(mapOf(receiver to instance, value to 2)))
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
        assertFailsWith<IllegalArgumentException> { restricted.call(target) }
        assertFailsWith<IllegalArgumentException> { restricted.call(target, 1, 2) }
        assertFailsWith<IllegalArgumentException> { restricted.callBy(emptyMap()) }
        assertFailsWith<NullPointerException> { restricted.call(null, 1) }
        assertFailsWith<IllegalAccessException> { restricted.call(target, "bad") }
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

    @Test fun revokingAccessWhileBindingPreventsInvocationAndRereads() {
        val target = Target(IllegalStateException())
        val restricted = metadata.expose(Target::fail)
        val receiver = restricted.parameters.first()
        val supplied = mapOf(receiver to target)
        var reads = 0
        val revoking = object : Map<KParameter, Any?> by supplied {
            override fun get(key: KParameter): Any? {
                reads++
                setIndexedAccessible(restricted, false)
                return supplied[key]
            }
        }
        setIndexedAccessible(restricted, true)
        assertFailsWith<IllegalAccessException> { restricted.callBy(revoking) }
        assertEquals(1, reads)
        assertFailsWith<IllegalAccessException> { restricted.callBy(supplied) }
        assertEquals(0, target.calls)
    }

    @Test fun retainingAnInvokerDoesNotRetainTheGrant() {
        val target = Target(IllegalStateException())
        val restricted = metadata.expose(Target::fail)
        setIndexedAccessible(restricted, true)
        val invoker = assertIs<IndexedInvoker>(indexedCallable(restricted))
        setIndexedAccessible(restricted, false)
        val args = mapOf(restricted.parameters.first() to target)
        assertFailsWith<IllegalAccessException> { invoker.dispatch(arrayOf(target, 1), null) }
        assertFailsWith<IllegalAccessException> { invoker.dispatchBy(args, restricted.parameters, null, true) }
        assertEquals(0, target.calls)
        setIndexedAccessible(restricted, true)
        assertSame(target.failure, assertFailsWith<InvocationTargetException> {
            invoker.dispatchBy(args, restricted.parameters, null, true)
        }.cause)
        assertEquals(1, target.calls)
    }

    @Test fun evenAnErrorFromTheTargetKeepsItsIdentityAsTheCause() {
        for (error in listOf(LinkageError(), object : VirtualMachineError() {})) {
            val target = Target(error)
            assertSame(error, assertFailsWith<InvocationTargetException> { declaration.call(target, 1) }.cause)
            assertEquals(1, target.calls)
        }
    }
}
