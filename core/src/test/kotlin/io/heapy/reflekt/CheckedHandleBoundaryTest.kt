package io.heapy.reflekt

import io.heapy.reflekt.access.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedDelegate
import io.heapy.reflekt.resolution.setIndexedAccessible
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.jvm.internal.FunctionBase
import kotlin.reflect.*
import kotlin.test.*

class CheckedHandleBoundaryTest {
    private class Owner {
        suspend fun echo(input: String) = input
        val content = "read"
    }

    @Test fun suspendHandleIncludesTheContinuationInItsInvokeArityOnly() {
        var calls = 0
        val completion = Continuation<String>(EmptyCoroutineContext) { error("unexpected resume") }
        val table = buildMetadata {
            add(Owner::echo, typeOf<(Owner, String) -> String>(), FUNCTION_PRIVATE or FUNCTION_SUSPEND, null) {
                calls++
                assertSame(completion, it[2])
                it[1] as String
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("input", PARAMETER_VALUE)
        }
        val handle = table.expose(Owner::echo)
        assertTrue(handle.isSuspend)
        assertEquals(2, handle.parameters.size)
        assertEquals(3, assertIs<FunctionBase<*>>(handle).arity)
        assertFalse(handle is Function2<*, *, *>)
        val invoke = assertIs<Function3<Owner, String, Continuation<String>, *>>(handle)
        assertFailsWith<IllegalAccessException> { invoke(Owner(), "hidden", completion) }
        setIndexedAccessible(handle, true)
        assertEquals("ok", invoke(Owner(), "ok", completion))
        assertFailsWith<IllegalArgumentException> { handle.call(Owner(), "missing") }
        assertEquals(1, calls)
    }

    @Test fun indexedDelegateUsesTheSelectedHandlesGrantAndNeverTheDeclarationsGrant() {
        val token = Any()
        var reads = 0
        val owner = Owner()
        val table = buildMetadata {
            addPlain(Owner::content, FUNCTION_PRIVATE, typeOf<String>(), typeOf<Owner>(), null) { owner.content }
            plainParameter(null, PARAMETER_INSTANCE)
            delegate {
                reads++
                assertSame(owner, it[0])
                token
            }
        }
        fun view() = assertIs<KProperty1<Owner, *>>(table.expose(Owner::content))
        val first = view()
        val other = view()
        assertTrue(hasAccessGrant(first))
        setIndexedAccessible(first, true)
        assertSame(token, indexedDelegate(first, owner))
        assertSame(token, first.getDelegate(owner))
        assertFailsWith<IllegalAccessException> { indexedDelegate(other, owner) }
        setIndexedAccessible(first, false)
        assertFailsWith<IllegalAccessException> { indexedDelegate(first, owner) }
        assertEquals(2, reads)
    }
}
