package io.heapy.reflekt

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.FUNCTION_PRIVATE
import io.heapy.reflekt.model.PARAMETER_INSTANCE
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.setIndexedAccessible
import java.lang.reflect.Proxy
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.KCallable
import kotlin.reflect.KProperty1
import kotlin.reflect.typeOf
import kotlin.test.*

class CheckedReferenceTest {
    private class Target(val value: Int) {
        fun read() = value
    }

    @Test fun boundReceiverRemainsPartOfIdentity() {
        val first = Target(10)
        val other = Target(10)
        verifyBound(first::value, other::value)
        verifyBound(first::read, other::read)
        val missing: String? = null
        verifyBound(missing::width, "x"::width)
        verifyBound(missing::lengthOrZero, "x"::lengthOrZero)
    }

    @OptIn(ExperimentalContextParameters::class)
    @Test fun capturedContextRemainsPartOfIdentity() {
        fun property(key: String) = object : PropertyReference1Impl(Target::class.java, "value", "getValue()I", 0) {
            override fun getBoundContextArguments() = arrayOf<Any?>(key)
        }
        fun function(key: String) = object : FunctionReferenceImpl(1, Target::class.java, "read", "read()I", 0) {
            override fun getBoundContextArguments() = arrayOf<Any?>(key)
        }
        verifyBound(property("a"), property("b"))
        verifyBound(function("a"), function("b"))
    }

    private fun verifyBound(reference: KCallable<*>, foreign: KCallable<*>) {
        val metadata = buildMetadata {
            add(reference, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { 10 }
        }
        val handle = metadata.expose(reference)
        assertTrue(reference == handle)
        assertTrue(handle == reference)
        assertEquals(reference.hashCode(), handle.hashCode())
        assertFalse(foreign == handle)
        assertFalse(handle == foreign)
    }

    @Test fun customKotlinPropertyKeepsItsOwnIdentityAndGrant() {
        verify(object : KProperty1<Target, Int> by Target::value {})
    }

    @Test fun customJavaPropertyKeepsItsOwnIdentityAndGrant() {
        val type = KProperty1::class.java
        val reference = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "getName" -> "value"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.single()
                else -> error("Unexpected callback ${method.name}")
            }
        }
        verify(reference as KProperty1<*, *>)
    }

    private fun verify(reference: KProperty1<*, *>) {
        val metadata = buildMetadata {
            add(reference, typeOf<(Target) -> Int>(), FUNCTION_PRIVATE, emptyList()) { args ->
                (args[0] as Target).value
            }
            parameter(null, PARAMETER_INSTANCE, emptyList())
        }
        val handle = metadata.expose(reference)
        val alias = metadata.expose(reference)
        assertFalse(Target::value == handle)
        assertFalse(handle == Target::value)
        assertFalse(reference == handle)
        assertFalse(handle == reference)
        assertEquals(handle, alias)
        assertEquals(handle.hashCode(), alias.hashCode())
        setIndexedAccessible(handle, true)
        assertFalse(indexedAccessible(alias))
        assertEquals(17, handle.callBy(mapOf(handle.parameters.single() to Target(17))))
        assertFailsWith<IllegalAccessException> { alias.call(Target(23)) }
        setIndexedAccessible(handle, false)
        assertFailsWith<IllegalAccessException> { handle.call(Target(17)) }
    }
}

private val String?.width get() = this?.length ?: 0
private fun String?.lengthOrZero() = this?.length ?: 0
