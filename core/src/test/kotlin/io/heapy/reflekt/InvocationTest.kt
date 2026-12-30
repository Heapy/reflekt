package io.heapy.reflekt

import io.heapy.reflekt.access.AccessGrant
import io.heapy.reflekt.access.CheckedFunction
import io.heapy.reflekt.model.*
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import java.lang.reflect.InvocationTargetException
import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.reflect.KParameter
import kotlin.reflect.typeOf
import kotlin.test.*

class InvocationTest {
    @Test fun anInvalidProjectedVarargCannotInventAnArrayComponent() {
        var calls = 0
        val fn = buildMetadata {
            addPlain(Child::collect, FUNCTION_PUBLIC, typeOf<Array<*>>(), typeOf<Child>(), typeOf<Any>()) {
                calls++
                it[1]
            }
            plainParameter(null, PARAMETER_INSTANCE)
            erasedParameter("items", PARAMETER_VALUE or PARAMETER_VARARG, emptyList(), Array<Any>::class, null)
        }.functions.getValue(Child::collect)
        val bound = BoundFunction(fn, Child())
        assertFailsWith<IllegalArgumentException> { bound.callBy(emptyMap()) }
        assertEquals(0, calls)
        val explicit = arrayOf("value")
        assertSame(explicit, bound.callBy(mapOf(bound.parameters.single() to explicit)))
        assertEquals(1, calls)
    }

    private class Target {
        fun combine(value: Int = 9, vararg extras: Int) = value + extras.sum()
        suspend fun fetch(name: String = "value") = name
    }

    private val method = buildMetadata {
        add(Target::combine, typeOf<(Target?, Int?, IntArray) -> Any?>(), FUNCTION_FINAL, emptyList()) { args ->
            val owner = args[0] as Target?
            val value = if (isOmitted(args[1])) 9 else args[1] as Int?
            val extras = if (isOmitted(args[2])) intArrayOf() else args[2] as IntArray
            if (value == null) null else owner?.combine(value, *extras)
        }
        parameter(null, PARAMETER_INSTANCE, emptyList())
        parameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
        parameter("extras", PARAMETER_VALUE or PARAMETER_VARARG, emptyList())
    }.functions.getValue(Target::combine)

    private open class Parent<T> {
        fun collect(vararg items: T) = items
    }

    private class Child : Parent<String>()

    @Test fun anOmittedVarargUsesTheProjectedComponentButExplicitArraysKeepTheirIdentity() {
        val fn = buildMetadata {
            add(Child::collect, typeOf<(Child, Array<out String>) -> Array<out String>>(), 0, emptyList()) { args ->
                if (isOmitted(args[1])) emptyArray<Any>() else args[1] as Array<*>
            }
            plainParameter(null, PARAMETER_INSTANCE)
            erasedParameter("items", PARAMETER_VALUE or PARAMETER_VARARG, emptyList(), Array<Any>::class, Array<Any>::class)
        }.functions.getValue(Child::collect)
        val receiver = Child()
        val bound = BoundFunction(fn, receiver)
        val arguments = mapOf(fn.parameters.first() to receiver)
        val first = assertIs<Array<*>>(fn.callBy(arguments))
        val second = assertIs<Array<*>>(bound.callBy(emptyMap()))
        assertEquals<Class<*>>(Array<String>::class.java, first.javaClass)
        assertEquals<Class<*>>(Array<String>::class.java, second.javaClass)
        assertTrue(first.isEmpty() && second.isEmpty())
        assertNotSame(first, second)
        val explicit = arrayOf<Any>(1)
        assertSame(explicit, fn.callBy(arguments + (fn.parameters.last() to explicit)))
        assertSame(explicit, bound.callBy(mapOf(bound.parameters.single() to explicit)))
    }

    @Test fun onlyACompletePositionalCallCanReachTheCheckedBody() {
        var received: Arguments? = null
        val fn = buildMetadata {
            add(Target::combine, typeOf<(Target, Int, IntArray) -> Int>(), FUNCTION_CHECKED_BODY, emptyList()) { args ->
                received = args
                42
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            plainParameter("extras", PARAMETER_VALUE or PARAMETER_VARARG)
        }.functions.getValue(Target::combine)
        val receiver = Target()
        val accepted = arrayOf<Any?>(receiver, 1, intArrayOf(2))
        for (size in listOf(0, 1, 2, 4)) {
            val input = accepted.copyOf(size)
            val error = assertFailsWith<IllegalArgumentException> { fn.call(*input) }
            val fromArray = assertFailsWith<IllegalArgumentException> { fn.dispatch(input, null) }
            assertEquals(error.message, fromArray.message)
            assertEquals("combine expects 3 arguments, got $size", error.message)
            assertNull(received)
        }
        assertEquals(42, fn.dispatch(accepted, null))
        assertSame(accepted, received)
    }

    private fun trackingSlots(reads: MutableList<Int>, bits: Int = method.bits): GeneratedFunction {
        val inputs = object : AbstractList<KParameter>() {
            override val size = method.slots.size
            override fun get(index: Int) = method.parameters[index].also { reads.add(index) }
        }
        return GeneratedFunction(method.reference, method.signature, bits, method.metadata,
            method.generics, method.body, inputs, null, null)
    }

    @Test fun retainedHandlesReuseTheReceiverCheckButObserveEveryGrantChange() {
        val reads = mutableListOf<Int>()
        val grant = AccessGrant(null, modifiers = 0)
        val declaration = trackingSlots(reads, FUNCTION_PRIVATE)
        reads.clear()
        val handle = CheckedFunction(declaration, grant)
        val target = Target()
        val extras = intArrayOf(2)
        assertFailsWith<NullPointerException> { handle.call(null, 5, extras) }
        assertFailsWith<IllegalAccessException> { handle.call(target, 5, extras) }
        grant[handle] = true
        assertEquals(7, handle.call(target, 5, extras))
        val keys = listOf("receiver", "value", "extras")
        val supplied = mapOf("receiver" to target, "value" to 5, "extras" to extras)
        assertEquals(7, handle.dispatchBy(supplied, keys, null, true))
        grant[handle] = false
        assertFailsWith<IllegalAccessException> { handle.dispatchBy(supplied, keys, null, true) }
        assertEquals(emptyList(), reads)
    }

    @Test fun namedBindingOnlyFetchesDescriptorsForOmissionsAndRequiredChecks() {
        val reads = mutableListOf<Int>()
        val fn = trackingSlots(reads)
        assertEquals(listOf(0), reads) // Classify the receiver once when freezing the declaration.
        reads.clear()
        val keys = listOf("receiver", "value", "extras")
        val supplied = mapOf("receiver" to Target(), "value" to 5, "extras" to intArrayOf(2))
        assertEquals(7, fn.dispatchBy(supplied, keys, null, true))
        assertEquals(emptyList(), reads)
        assertNull(fn.dispatchBy(supplied + ("value" to null), keys, null, true))
        assertEquals(emptyList(), reads)
        assertEquals(11, fn.dispatchBy(supplied - "value", keys, null, true))
        // Check the omitted parameter, then the explicit vararg before evaluating its predecessor's default.
        assertEquals(listOf(1, 2), reads)
        reads.clear()
        assertFailsWith<IllegalArgumentException> { fn.dispatchBy(supplied - "receiver", keys, null, true) }
        assertEquals(listOf(0), reads)
    }

    @Test fun bindingRespectsNullOmissionVarargAndCallerKeys() {
        val target = Target()
        val bound = BoundFunction(method, target)
        val (value, extras) = bound.parameters
        assertEquals(0, value.index)
        assertEquals(1, extras.index)
        assertEquals(typeOf<Int?>(), value.type)
        assertTrue(value.isOptional)
        assertFalse(value.isVararg)
        assertEquals(typeOf<IntArray>(), extras.type)
        assertFalse(extras.isOptional)
        assertTrue(extras.isVararg)
        assertEquals(9, bound.callBy(emptyMap()))
        assertEquals(12, bound.callBy(mapOf(extras to intArrayOf(1, 2))))
        assertNull(bound.callBy(mapOf(value to null)))
        assertNull(BoundFunction(method, null).callBy(emptyMap()))
        assertEquals(5, bound.call(3, intArrayOf(2)))
        assertEquals(5, method.call(target, 3, intArrayOf(2)))
        assertEquals(5, bound.dispatchBy(mapOf("value" to 3, "extras" to intArrayOf(2)), listOf("value", "extras"), null, true))
        assertFailsWith<IllegalArgumentException> { bound.call(3) }
        assertFailsWith<IllegalArgumentException> { bound.call(target, 3, intArrayOf(2)) }
        assertFailsWith<IllegalArgumentException> { method.callBy(emptyMap()) }
        assertFails { (bound.parameters as MutableList<*>).clear() }
    }

    @Test fun omittedArgumentNeverRunsBeforeTheLastSuppliedSlotIsValidated() {
        var entries = 0
        val declaration = buildMetadata {
            add(Target::combine, typeOf<(Target, Int, IntArray) -> Int>(), FUNCTION_FINAL, emptyList()) { args ->
                entries++
                val value = if (isOmitted(args[1])) 9 else args[1] as Int
                val extras = if (isOmitted(args[2])) intArrayOf() else args[2] as IntArray
                (args[0] as Target).combine(value, *extras)
            }
            parameter(null, PARAMETER_INSTANCE, emptyList())
            parameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
            parameter("extras", PARAMETER_VALUE or PARAMETER_VARARG, emptyList())
        }.functions.getValue(Target::combine)
        val receiver = Target()
        for (fn in listOf(declaration, BoundFunction(declaration, receiver))) {
            val keys = fn.parameters.map { it.name ?: "owner" }
            val visits = mutableListOf<String>()
            val values = mutableMapOf<String, Any>("owner" to receiver, "extras" to arrayOf(1))
            val observed = object : Map<String, Any> by values {
                override fun containsKey(key: String) = values.containsKey(key).also { visits += "has $key" }
                override fun get(key: String) = values[key].also { visits += "get $key" }
            }
            val start = entries
            assertFailsWith<IllegalArgumentException> { fn.dispatchBy(observed, keys, null, true) }
            assertEquals(start, entries)
            val reads = keys.flatMap { if (it == "value") listOf("has $it") else listOf("has $it", "get $it") }
            assertEquals(reads, visits)
            values["extras"] = intArrayOf(3)
            visits.clear()
            assertEquals(12, fn.dispatchBy(observed, keys, null, true))
            assertEquals(start + 1, entries)
            assertEquals(reads, visits)
        }
    }

    @Test fun publishedArityIncludesTheReceiverUntilItIsBound() {
        val target = Target()
        val bound = BoundFunction(method, target)
        assertFailsWith<UnsupportedOperationException> { (method.parameters as MutableList<*>).clear() }
        val short = assertFailsWith<IllegalArgumentException> { method.call(target, 3) }
        val long = assertFailsWith<IllegalArgumentException> { bound.call(target, 3, intArrayOf()) }
        assertEquals("combine expects 3 arguments, got 2", short.message)
        assertEquals("combine expects 2 arguments, got 3", long.message)
        assertEquals(5, method.call(target, 3, intArrayOf(2)))
        assertEquals(5, bound.call(3, intArrayOf(2)))
    }

    @Test fun comparingAliasesDelegatesEqualityEvenForTheSameBoundOwner() {
        var comparisons = 0
        val owner = object {
            override fun equals(other: Any?): Boolean { comparisons++; return this === other }
            override fun hashCode(): Int = error("Unexpected bound owner hash")
        }
        val subject = Target()
        fun key() = BoundFunction(method, subject, null, owner, null).parameters.first()
        val left = key()
        assertTrue(left == left)
        assertEquals(0, comparisons)
        assertTrue(left == key())
        assertEquals(1, comparisons)
    }

    @Test fun namedKeysIncludeTheBindingAndForeignKeysLeaveDefaultsIntact() {
        val target = Target()
        val first = BoundFunction(method, target)
        val repeated = BoundFunction(method, target)
        val other = BoundFunction(method, Target())
        val value = first.parameters[0]
        assertEquals(value, repeated.parameters[0])
        assertEquals(value.hashCode(), repeated.parameters[0].hashCode())
        assertNotEquals(value, other.parameters[0])
        assertNotEquals(value, method.parameters[1])
        assertEquals(11, repeated.callBy(mapOf(value to 11)))
        assertEquals(9, other.callBy(mapOf(value to 11)))
        assertEquals(9, other.callBy(mapOf(first.parameters[1] to intArrayOf(2))))
    }

    @Test fun aSuspendedBoundCallResumesOnceAndKeepsItsDefault() {
        lateinit var resume: Continuation<String>
        val declaration = buildMetadata {
            add(Target::fetch, typeOf<(Target, String) -> String>(), FUNCTION_SUSPEND, emptyList()) { args ->
                val owner = args[0] as Target
                val operation: suspend () -> String = {
                    val name = if (isOmitted(args[1])) owner.fetch() else owner.fetch(args[1] as String)
                    val response = suspendCoroutine<String> { resume = it }
                    "$name=$response"
                }
                // This hand-written test adapter receives the continuation in the final JVM slot.
                @Suppress("UNCHECKED_CAST")
                operation.startCoroutineUninterceptedOrReturn(args.last()!! as Continuation<String>)
            }
            parameter(null, PARAMETER_INSTANCE, emptyList())
            parameter("name", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
        }.functions.getValue(Target::fetch)
        val bound = BoundFunction(declaration, Target())
        val raw = assertFailsWith<IllegalArgumentException> { declaration.call(Target(), "missing") }
        val captured = assertFailsWith<IllegalArgumentException> { bound.call("missing") }
        assertEquals("fetch expects 3 arguments, got 2", raw.message)
        assertEquals("fetch expects 2 arguments, got 1", captured.message)
        val answers = mutableListOf<Any?>()
        val task: suspend () -> Any? = {
            val first = bound.invokeSuspendingBy(emptyMap())
            first to bound.invokeSuspending(arrayOf("next"))
        }
        task.startCoroutine(Continuation(EmptyCoroutineContext) { answers += it.getOrThrow() })
        assertTrue(answers.isEmpty())
        resume.resume("one")
        assertTrue(answers.isEmpty())
        resume.resume("two")
        assertEquals("value=one" to "next=two", answers.single())
        val previous = resume
        val failure = assertFailsWith<InvocationTargetException> { bound.callBy(emptyMap()) }
        assertIs<NullPointerException>(failure.cause)
        assertSame(previous, resume)
    }
}
