package io.heapy.reflekt

import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.*
import kotlin.test.*

class ModifierStorageTest {
    private fun combine(prefix: String? = "", item: String) = prefix.orEmpty() + item
    private class State(var count: Int)

    @Test fun getterAndSetterReceiversKeepDistinctKeysInEitherRegistrationOrder() {
        val key = State::count
        fun build(setterFirst: Boolean) = buildMetadata {
            for (setter in listOf(setterFirst, !setterFirst)) {
                if (setter) add(key, typeOf<(State, Int) -> Unit>(), FUNCTION_SETTER, emptyList()) { Unit }
                else add(key, typeOf<(State) -> Int>(), FUNCTION_FINAL, emptyList()) { 0 }
                plainParameter(null, PARAMETER_INSTANCE)
                if (setter) plainParameter("count", PARAMETER_VALUE)
            }
        }
        val first = build(false)
        val second = build(true)
        val getter = first.functions.getValue(key).parameters.single()
        val setter = first.setters.getValue(key).parameters.first()
        assertNotEquals(getter, setter)
        assertEquals(getter, second.functions.getValue(key).parameters.single())
        assertEquals(setter, second.setters.getValue(key).parameters.first())
    }

    @Test fun projectedParametersCheckDifferentJvmTypesForDirectAndDefaultCalls() {
        var entries = 0
        val error = ClassCastException()
        val key = this::combine
        val method = buildMetadata {
            add(key, typeOf<(String?, String) -> String>(), FUNCTION_FINAL, emptyList()) {
                entries++
                throw error
            }
            plainParameter("prefix", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            erasedParameter("item", PARAMETER_VALUE, emptyList(), Number::class, CharSequence::class)
        }.functions.getValue(key)
        val (prefix, item) = method.parameters
        assertTrue(prefix.isOptional)
        assertFalse(item.isOptional)
        assertEquals(1, item.index)
        assertEquals(typeOf<String>(), item.type)
        assertSame(error, assertFailsWith<InvocationTargetException> { method.call("", 2) }.cause)
        assertFailsWith<IllegalArgumentException> { method.call("", "item") }
        val count = entries
        assertFailsWith<IllegalArgumentException> { method.callBy(mapOf(item to 2)) }
        assertEquals(count, entries)
        assertSame(error, assertFailsWith<InvocationTargetException> { method.callBy(mapOf(item to "item")) }.cause)
    }

    @OptIn(ExperimentalContextParameters::class)
    @Test fun typedMirrorsKeepEveryIndependentFlagOfTheirOwnDeclaration() {
        val key = this::combine
        val flags = FUNCTION_OPEN or FUNCTION_INFIX or FUNCTION_OPERATOR or FUNCTION_EXTERNAL or FUNCTION_INLINE
        val visibilityFlags = mapOf(
            FUNCTION_PUBLIC to KVisibility.PUBLIC, FUNCTION_PROTECTED to KVisibility.PROTECTED,
            FUNCTION_INTERNAL to KVisibility.INTERNAL, FUNCTION_PRIVATE to KVisibility.PRIVATE,
        )
        val roles = mapOf(
            PARAMETER_INSTANCE to KParameter.Kind.INSTANCE, PARAMETER_EXTENSION to KParameter.Kind.EXTENSION_RECEIVER,
            PARAMETER_VALUE to KParameter.Kind.VALUE, PARAMETER_CONTEXT to KParameter.Kind.CONTEXT,
        )
        for ((mask, visibility) in visibilityFlags) for ((bits, kind) in roles) {
            val method: KFunction<*> = buildMetadata {
                add(key, typeOf<(Any, Any) -> Any>(), flags or mask, emptyList()) { null }
                plainParameter(null, bits or PARAMETER_VARARG)
                plainParameter("other", PARAMETER_OPTIONAL or PARAMETER_VALUE)
            }.functions.getValue(key)
            assertEquals(visibility, method.visibility)
            assertTrue(method.isOpen && method.isInfix && method.isOperator && method.isExternal && method.isInline)
            assertFalse(method.isAbstract || method.isFinal || method.isSuspend)
            val (first, next) = method.parameters
            assertEquals(kind, first.kind)
            assertTrue(first.isVararg && !first.isOptional)
            assertTrue(next.isOptional && !next.isVararg)
        }
    }
}
