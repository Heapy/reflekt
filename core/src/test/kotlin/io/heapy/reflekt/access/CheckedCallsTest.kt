package io.heapy.reflekt.access

import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.FUNCTION_INTERNAL
import io.heapy.reflekt.model.PARAMETER_VALUE
import kotlin.jvm.internal.FunctionBase
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.KTypeProjection
import kotlin.reflect.typeOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CheckedCallsTest {
    @Test fun everyJvmInvokeForwardsEachArgumentExactlyOnceInOrder() {
        val projection = KTypeProjection.invariant(typeOf<Any?>())
        for (size in 0..22) {
            val contract = Class.forName("kotlin.jvm.functions.Function$size")
            val signature = "invoke(" + "Ljava/lang/Object;".repeat(size) + ")Ljava/lang/Object;"
            val reference = FunctionReferenceImpl(size, contract, "invoke", signature, 0)
            var calls = 0
            val metadata = buildMetadata {
                val type = classType(contract.kotlin, false, false, *Array(size + 1) { projection })
                add(reference, type, FUNCTION_INTERNAL, emptyList()) { args ->
                    calls++
                    args
                }
                repeat(size) { plainParameter("arg$it", PARAMETER_VALUE) }
            }
            val endpoint = metadata.expose(reference)
            assertTrue(contract.isInstance(endpoint), "Missing Function$size")
            assertEquals(size, assertIs<FunctionBase<*>>(endpoint).arity)
            val method = contract.getMethod("invoke", *Array(size) { Any::class.java })
            val sent = Array(size) { Any() }
            val received = assertIs<Array<*>>(method.invoke(endpoint, *sent))
            assertEquals(1, calls, "Function$size")
            assertEquals(size, received.size)
            for (i in sent.indices) assertSame(sent[i], received[i], "Function$size argument $i")
        }
    }
}
