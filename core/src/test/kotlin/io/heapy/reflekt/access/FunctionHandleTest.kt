package io.heapy.reflekt.access

import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.setIndexedAccessible
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.*
import kotlin.test.*

@OptIn(ExperimentalContextParameters::class)
class FunctionHandleTest {
    private class Target(val value: Int) {
        fun read() = value
    }

    @Test fun functionIdentityComesFromTheTokenButAccessComesFromTheReader() {
        val owner = Target(17)
        val context = arrayOf<Any?>(Any(), 23)
        val token = object : FunctionReferenceImpl(0, owner, Target::class.java, "read", "read()I", 0) {
            override fun getBoundContextArguments() = context
        }
        val table = buildMetadata {
            add(token, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { owner.read() }
        }
        val fn = table.functions.getValue(token)
        fun view(grant: AccessGrant) = FunctionHandle(CheckedFunction(fn, grant), token)
        val permission = AccessGrant(null, 0)
        val handle = view(permission)
        val other = view(AccessGrant(null, 0))
        assertSame(permission, handle.grant())
        assertSame<KCallable<*>>(token, handle.reader.declaration.reference)
        assertEquals(Target::class, handle.owner)
        assertEquals("read", handle.name)
        assertEquals("read()I", handle.signature)
        assertSame(owner, handle.boundReceiver)
        assertEquals(context.toList(), handle.getBoundContextArguments()?.toList())
        assertSame(token.compute(), handle.compute())
        assertEquals(token.hashCode(), handle.hashCode())
        assertEquals(handle, other)
        assertTrue(handle.equals(token))
        assertFalse(handle.equals(Target(23)::read))
        assertFalse(handle.equals(null))
        assertFalse(handle.equals(Any()))
        assertFailsWith<IllegalAccessException> { handle.call() }
        setIndexedAccessible(handle, true)
        assertTrue(indexedAccessible(handle))
        assertEquals(17, handle.call())
        assertEquals(17, handle.callBy(emptyMap<KParameter, Any?>()))
        assertFailsWith<IllegalAccessException> { other.call() }
        setIndexedAccessible(handle, false)
        assertFailsWith<IllegalAccessException> { handle.callBy(emptyMap<KParameter, Any?>()) }
    }

    @OptIn(ExperimentalCompanionExtensions::class)
    @Test fun checkedPropertyForwardsItsDeclarationAndMetadata() {
        val owner = Target(23)
        val context = arrayOf<Any?>("tenant")
        val key = object : PropertyReference1Impl(Target::class.java, "value", "getValue()I", 0) {
            override fun getBoundReceiver() = owner
            override fun getBoundContextArguments() = context
        }
        for (flags in listOf(FUNCTION_FINAL or FUNCTION_CONST, FUNCTION_OPEN or FUNCTION_LATEINIT, FUNCTION_ABSTRACT)) {
            val table = buildMetadata {
                add(key, typeOf<(Target) -> Int>(), FUNCTION_PRIVATE or flags,
                    emptyList()) { (it[0] as Target).value }
                parameter(null, PARAMETER_INSTANCE, emptyList())
            }
            val fn = table.functions.getValue(key)
            val handle = CheckedProperty(fn, null)
            assertSame(owner, handle.boundReceiver)
            assertEquals(context.toList(), handle.getBoundContextArguments()?.toList())
            assertSame(key.compute(), handle.compute())
            assertEquals(key.owner, handle.owner)
            assertEquals("getValue()I", handle.signature)
            assertEquals("value", handle.name)
            assertEquals(flags and FUNCTION_FINAL != 0, handle.isFinal)
            assertEquals(flags and FUNCTION_OPEN != 0, handle.isOpen)
            assertEquals(flags and FUNCTION_ABSTRACT != 0, handle.isAbstract)
            assertEquals(flags and FUNCTION_CONST != 0, handle.isConst)
            assertEquals(flags and FUNCTION_LATEINIT != 0, handle.isLateinit)
            assertFalse(handle.isSuspend)
            assertEquals(KVisibility.PRIVATE, handle.visibility)
            assertEquals(typeOf<Int>(), handle.returnType)
            assertEquals(owner::class, handle.container)
            assertNull(handle.companionExtensionClass)
            assertSame(fn.parameters, handle.parameters)
            assertSame(fn.typeParameters, handle.typeParameters)
            assertEquals(fn.annotations, handle.annotations)
        }
    }
}
