package io.heapy.reflekt

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.setIndexedAccessible
import java.lang.reflect.InaccessibleObjectException
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.typeOf
import kotlin.test.*

class CheckedDispatchTest {
    private class Row {
        var calls = 0
        val failure = IllegalArgumentException("inside target")
        fun plus(delta: Int): Int {
            calls++
            if (delta < 0) throw failure
            return 40 + delta
        }
    }

    @Test fun onlyTheOwnerOfTheArgumentChecksWrapsTheTargetFailure() {
        for (flags in listOf(FUNCTION_PUBLIC, FUNCTION_CHECKED_BODY)) {
            val row = Row()
            val function = buildMetadata {
                addPlain(Row::plus, flags, typeOf<Int>(), typeOf<Row>(), typeOf<Int>()) { args ->
                    val receiver = args[0] as Row
                    val delta = intArgument(args[1])
                    if (flags == FUNCTION_CHECKED_BODY) {
                        try {
                            receiver.plus(delta)
                        } catch (failure: Throwable) {
                            throw invocationFailure(failure)
                        }
                    } else receiver.plus(delta)
                }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("delta", PARAMETER_VALUE)
            }.functions.getValue(Row::plus)
            val (instance, delta) = function.parameters
            fun named(value: Any?) = function.callBy(mapOf(delta to value, instance to row))
            assertEquals(42, function.call(row, 2))
            assertEquals(42, named(2))
            assertFailsWith<NullPointerException> { function.call(null, 2) }
            assertFailsWith<IllegalArgumentException> { function.call(row, 2L) }
            assertFailsWith<IllegalArgumentException> { named(null) }
            assertEquals(2, row.calls)
            assertSame(row.failure, assertFailsWith<InvocationTargetException> { function.call(row, -1) }.cause)
            assertSame(row.failure, assertFailsWith<InvocationTargetException> { named(-1) }.cause)
            assertEquals(4, row.calls)
        }
    }

    @Test fun relinkingTheSameDeclarationPreservesItsPromotedHandleAndGrant() {
        val handle = assertIs<SharedFunction>(sharedFunctionReference(Row::class, "plus", "plus(I)I", 2))
        val row = Row()
        val target = buildMetadata {
            addPlain(handle, FUNCTION_PRIVATE, typeOf<Int>(), typeOf<Row>(), typeOf<Int>()) {
                (it[0] as Row).plus(intArgument(it[1]))
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("delta", PARAMETER_VALUE)
        }.linkShared().functions.getValue(handle)
        val checked = indexedCallable(handle)
        setIndexedAccessible(checked, true)
        val alias = assertIs<SharedFunction>(sharedFunctionReference(Row::class, "plus", "plus(I)I", 2))
        assertEquals(handle, alias)
        assertFailsWith<IllegalStateException> { alias.protect(assertIs<InvocationView>(checked)) }
        assertNull(alias.canonical)
        assertFailsWith<IllegalStateException> { alias.invoke(row, 2) }
        handle.link(target)
        assertSame(checked, indexedCallable(handle))
        assertEquals(42, handle.invoke(row, 2))
        setIndexedAccessible(handle, false)
        assertFailsWith<IllegalAccessException> { checked.call(row, 2) }
        assertEquals(1, row.calls)
    }

    private enum class State { ON }

    @Test fun inheritedEnumAccessRequiresAnOpenJavaLangModuleBeforeTheGrantChanges() {
        val method = ProtectedEnumMethod(State::class.java, "clone")
        val table = buildMetadata {
            addPlain(method, FUNCTION_PROTECTED, typeOf<Any>(), typeOf<State>(), null) { State.ON }
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val checked = table.expose(method)
        assertFalse(indexedAccessible(checked))
        if (Enum::class.java.module.isOpen("java.lang", method.javaClass.module)) {
            setIndexedAccessible(checked, true)
            assertTrue(indexedAccessible(checked))
            assertSame(State.ON, checked.call(State.ON))
            setIndexedAccessible(checked, false)
        } else {
            assertFailsWith<InaccessibleObjectException> { setIndexedAccessible(checked, true) }
        }
        assertFalse(indexedAccessible(checked))
        assertFailsWith<IllegalAccessException> { checked.call(State.ON) }
    }
}
