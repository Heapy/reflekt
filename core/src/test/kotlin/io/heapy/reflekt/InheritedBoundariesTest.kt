package io.heapy.reflekt

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.invocation.isOmitted
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.setIndexedAccessible
import java.lang.reflect.InvocationTargetException
import kotlin.reflect.typeOf
import kotlin.test.*

class InheritedBoundariesTest {
    private class Owner

    @Test fun nullReceiverAndAnOverrideThrowingTheSameErrorCrossDifferentBoundaries() {
        val cause = NullPointerException("target")
        val calls = mutableListOf<String>()
        val receiver = object {
            override fun hashCode(): Int { calls += "hashCode"; throw cause }
            override fun toString(): String { calls += "toString"; throw cause }
            override fun equals(other: Any?): Boolean { calls += "equals"; throw cause }
        }
        val table = buildMetadata {
            for (name in listOf("equals", "hashCode", "toString")) addAnyMethod(Owner::class, name, FUNCTION_PUBLIC)
        }.linkShared()
        for (fn in table.functions.values) {
            fun direct(value: Any?): Any? = if (fn.name == "equals")
                assertIs<Function2<Any?, Any?, *>>(fn.reference)(value, null)
            else assertIs<Function1<Any?, *>>(fn.reference)(value)
            fun indexed(value: Any?) = if (fn.name == "equals") fn.call(value, null) else fn.call(value)

            calls.clear()
            for (invoke in listOf(::direct, ::indexed)) {
                assertFailsWith<NullPointerException> { invoke(null) }
                assertSame(cause, assertFailsWith<InvocationTargetException> { invoke(receiver) }.cause)
            }
            assertEquals(listOf(fn.name, fn.name), calls)
        }
    }

    @Test fun aHashCollisionIsNotAnInheritedMethodName() {
        for ((method, name) in listOf("equals" to "fRuals", "hashCode" to "iBshCode", "toString" to "uPString")) {
            assertEquals(method.hashCode(), name.hashCode())
            val compact = assertFailsWith<IllegalStateException> {
                buildMetadata { addAnyMethod(Owner::class, name, FUNCTION_PUBLIC) }
            }
            assertContains(compact.message.orEmpty(), "Unknown Any method $name")
            val explicit = assertFailsWith<IllegalStateException> {
                buildMetadata { inherited(name, typeOf<(Owner) -> String>(), FUNCTION_PUBLIC) }
            }
            assertContains(explicit.message.orEmpty(), "Unknown inherited method $name")
        }
    }

    private open class Protected protected constructor(val number: Int = 17) {
        protected fun read(delta: Int = 4) = number + delta
        companion object {
            val constructor = ::Protected
            val method = Protected::read
        }
    }

    @Test fun onlyAProtectedConstructorsMaskStubCanBeInvokedWithoutOpeningTheHandle() {
        val table = buildMetadata {
            add(Protected.constructor, typeOf<(Int) -> Protected>(), FUNCTION_PROTECTED or FUNCTION_CONSTRUCTOR,
                emptyList()) { args ->
                if (isOmitted(args[0])) Protected.constructor(17) else Protected.constructor(args[0] as Int)
            }
            plainParameter("number", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            add(Protected.method, typeOf<(Protected, Int) -> Int>(), FUNCTION_PROTECTED, emptyList()) { args ->
                Protected.method(args[0] as Protected, if (isOmitted(args[1])) 4 else args[1] as Int)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("delta", PARAMETER_VALUE or PARAMETER_OPTIONAL)
        }
        val ctor = table.expose(Protected.constructor)
        val method = table.expose(Protected.method)
        val instance = assertIs<Protected>(ctor.callBy(emptyMap()))
        assertEquals(17, instance.number)
        assertFailsWith<IllegalAccessException> { ctor.call(3) }
        assertFailsWith<IllegalAccessException> { ctor.callBy(mapOf(ctor.parameters.single() to 3)) }
        val receiver = mapOf(method.parameters.first() to instance)
        assertFailsWith<IllegalAccessException> { method.callBy(receiver) }
        setIndexedAccessible(method, true)
        assertEquals(21, method.callBy(receiver))
        assertFailsWith<IllegalAccessException> { ctor.call(3) }
        setIndexedAccessible(ctor, true)
        assertEquals(3, assertIs<Protected>(ctor.call(3)).number)
    }
}
