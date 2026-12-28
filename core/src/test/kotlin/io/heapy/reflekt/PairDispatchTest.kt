package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedCallable
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.KClassifier
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import kotlin.test.*

class PairDispatchTest {
    private abstract class Operation {
        var defaults = 0
        abstract fun evaluate(value: Int = 1 + ++defaults): Int
    }

    private class Add(private val base: Int, private val failure: Throwable? = null) : Operation() {
        var calls = 0
        override fun evaluate(value: Int): Int {
            calls++
            if (failure != null) throw failure
            return base + value
        }
    }

    private fun reference(arity: Int = 2) =
        assertIs<SharedFunction>(sharedFunctionReference(Operation::class, "evaluate", "evaluate(I)I", arity))

    private fun publish(
        handle: SharedFunction, extra: Int = 0, ownerType: KType = typeOf<Operation>(),
    ) = buildMetadata {
        val body = PairInvoker { first, second ->
            val owner = first as Operation
            if (isOmitted(second)) owner.evaluate() else owner.evaluate(intArgument(second))
        }
        addPlain(handle, FUNCTION_DECLARED or FUNCTION_ABSTRACT or extra, typeOf<Int>(),
            ownerType, typeOf<Int>(), body)
        plainParameter(null, PARAMETER_INSTANCE)
        plainParameter("value", PARAMETER_VALUE or PARAMETER_OPTIONAL)
    }.linkShared().functions.getValue(handle)

    @Test fun anAbstractPairDispatchesOnEachReceiverAndOnlyOmissionsRunTheDefault() {
        val handle = reference()
        val method = publish(handle)
        assertSame(method, indexedCallable(handle))
        assertTrue(method.isAbstract)
        val (instance, value) = method.parameters
        val left = Add(40)
        val right = Add(10)
        assertEquals(42, handle.invoke(left, 2.toByte()))
        assertEquals(12, method.call(right, 2.toShort()))
        assertEquals(42, method.callBy(mapOf(value to 2, instance to left)))
        assertEquals(0, left.defaults + right.defaults)
        assertEquals(12, method.callBy(mapOf(instance to right)))
        assertEquals(13, BoundFunction(method, right).callBy(emptyMap()))
        assertEquals(0, left.defaults)
        assertEquals(2, right.defaults)
        assertEquals(2, left.calls)
        assertEquals(3, right.calls)
    }

    @Test fun invalidScalarAndNamedArgumentsNeverReachTheTargetOrItsDefault() {
        val handle = reference()
        val fn = publish(handle)
        val row = Add(40)
        val (instance, value) = fn.parameters
        assertFailsWith<NullPointerException> { handle.invoke(null, 2) }
        assertFailsWith<IllegalArgumentException> { handle.invoke(Any(), 2) }
        assertFailsWith<IllegalArgumentException> { fn.callBy(mapOf(value to 2)) }
        for (invalid in listOf(null, "2", 2L)) {
            assertFailsWith<IllegalArgumentException> { handle.invoke(row, invalid) }
            assertFailsWith<IllegalArgumentException> { fn.call(row, invalid) }
            assertFailsWith<IllegalArgumentException> { fn.callBy(mapOf(instance to row, value to invalid)) }
        }
        assertEquals(0, row.calls)
        assertEquals(0, row.defaults)
    }

    @Test fun targetFailuresRetainTheirIdentityAcrossScalarArrayAndDefaultCalls() {
        val handle = reference()
        val fn = publish(handle)
        for (cause in listOf(ClassCastException(), NullPointerException(), IllegalArgumentException(), LinkageError())) {
            val row = Add(40, cause)
            assertSame(cause, assertFailsWith<InvocationTargetException> { handle.invoke(row, 2) }.cause)
            assertSame(cause, assertFailsWith<InvocationTargetException> { fn.call(row, 2) }.cause)
            assertSame(cause, assertFailsWith<InvocationTargetException> {
                fn.callBy(mapOf(fn.parameters.first() to row))
            }.cause)
            assertEquals(1, row.defaults)
            assertEquals(3, row.calls)
        }
    }

    @Test fun anUnrelatedFailureNeverConsultsAUserClassifier() {
        var reads = 0
        val ownerType = object : KType by typeOf<Operation>() {
            override val classifier: KClassifier get() {
                reads++
                return Operation::class
            }
        }
        val handle = reference()
        val fn = publish(handle, ownerType = ownerType)
        val cause = IllegalStateException("target")
        val row = Add(0, cause)
        val before = reads
        assertSame(cause, assertFailsWith<InvocationTargetException> { handle.invoke(row, 2) }.cause)
        assertSame(cause, assertFailsWith<InvocationTargetException> { fn.call(row, 2) }.cause)
        assertEquals(before, reads)
        // A genuine argument error must still consult the classifier to distinguish a failed cast.
        assertFailsWith<IllegalArgumentException> { handle.invoke(Any(), 2) }
        assertTrue(reads > before)
        assertEquals(2, row.calls)
    }

    @Test fun malformedArityAndSuspendPairsFailBeforePublication() {
        for ((arity, flags) in listOf(0 to 0, 1 to 0, 2 to FUNCTION_SUSPEND)) {
            val handle = reference(arity)
            assertFailsWith<IllegalArgumentException> { publish(handle, flags) }
            assertNull(handle.canonical)
            assertFailsWith<IllegalStateException> { handle.invoke(Add(40), 2) }
        }
    }
}
