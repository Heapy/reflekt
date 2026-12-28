package io.heapy.reflekt.access

import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.*
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.*
import kotlin.test.*

class AccessBoundariesTest {
    private class Row(val text: String) {
        fun read() = text
    }

    private fun view(token: KProperty1<*, *>) = buildMetadata {
        add(token, typeOf<(Row) -> String>(), FUNCTION_PRIVATE, emptyList()) { args -> (args[0] as Row).text }
        plainParameter(null, PARAMETER_INSTANCE)
    }.expose(token) as CheckedProperty

    @Test fun customPropertyWithoutAJvmTokenUsesItselfForComputeAndHasNoCapturedReceiver() {
        val token = object : KProperty1<Row, String> by Row::text {}
        val handle = view(token)
        assertSame(token, declarationReference(handle))
        assertNull(declarationOwner(handle))
        assertNull(handle.owner)
        assertNull(handle.signature)
        assertSame(CallableReference.NO_RECEIVER, handle.boundReceiver)
        assertSame<KCallable<*>>(handle, handle.compute())
        assertFalse(handle.equals(token))
        assertFalse(handle.equals(Any()))
    }

    @Test fun aComputedPropertyCanRecognizeTheSameDeclarationThroughItsCheckedAlias() {
        val reflected = object : KProperty1<Row, String> by Row::text {
            override fun equals(other: Any?) = this === other || (other is CallableReference && other.compute() === this)
            override fun hashCode() = Row::text.hashCode()
        }
        val token = object : PropertyReference1Impl(Row::class.java, "text", "getText()Ljava/lang/String;", 0) {
            override fun computeReflected(): KCallable<*> = reflected
        }
        val checked = view(token)
        val ordinary = view(Row::text)
        assertSame<KCallable<*>>(reflected, checked.compute())
        assertTrue(checked.equals(reflected))
        assertTrue(reflected.equals(checked))
        assertEquals(checked.hashCode(), reflected.hashCode())
        assertFalse(ordinary.equals(reflected))
        assertFalse(reflected.equals(ordinary))
        assertFalse(indexedAccessible(checked))
    }

    @Test fun aJvmPropertyWithoutAComputedMirrorKeepsItsCheckedView() {
        val token = object : PropertyReference1Impl(Row::class.java, "text", "getText()Ljava/lang/String;", 0) {
            override fun computeReflected(): KCallable<*>? = null
        }
        val checked = view(token)
        assertSame<KCallable<*>>(checked, checked.compute())
        assertFailsWith<IllegalAccessException> { checked.call(Row("closed")) }
    }

    @Test fun aFunctionReferenceFacadeKeepsTheSameGrantWhenUnwrappedForInvocation() {
        val token = FunctionReferenceImpl(1, Row::class.java, "read", "read()Ljava/lang/String;", 0)
        val metadata = buildMetadata {
            add(token, typeOf<(Row) -> String>(), FUNCTION_PRIVATE, emptyList()) { args -> (args[0] as Row).read() }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val reader = CheckedFunction(metadata.functions.getValue(token), AccessGrant(null, 0))
        val checked = FunctionHandle(reader, token)
        assertSame<KCallable<*>>(token, declarationReference(checked))
        assertSame<KCallable<*>>(reader, indexedCallable(checked))
        assertSame<KFunction<*>>(reader, indexedFunction(checked))
        assertFailsWith<IllegalAccessException> { indexedCallable(checked).call(Row("closed")) }
        setIndexedAccessible(checked, true)
        assertEquals("allowed", indexedCallable(checked).call(Row("allowed")))
        setIndexedAccessible(reader, false)
        assertFalse(indexedAccessible(checked))
    }
}
