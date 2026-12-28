package io.heapy.reflekt

import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class IncompleteSetterTest {
    private open class Parent<T>(var content: T)
    private class Child : Parent<String>("original")
    private class Missing<U>

    private fun linked(incomplete: Boolean): ClassMetadata {
        val missing = MetadataBuilder().apply { declare(Missing::class, "U", KVariance.INVARIANT) }.parameterType(0, false)
        val installed = buildMetadata {
            declare(Parent::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
            val slot = parameterType(0, false)
            val owner = classType(Parent::class, false, false, KTypeProjection.invariant(slot))
            val key = Parent<String>::content
            addPlain(key, FUNCTION_DECLARED, slot, owner, null) { "installed:" + (it[0] as Child).content }
            plainParameter(null, PARAMETER_INSTANCE)
            addPlain(key, FUNCTION_SETTER, typeOf<Unit>(), owner, if (incomplete) missing else slot) {
                (it[0] as Child).content = "new:" + it[1]
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
            complete(COMPLETE_PROPERTIES)
        }
        return MetadataBuilder().apply {
            val key = Child::content
            complete(COMPLETE_DECLARED_PROPERTIES)
            supertypes(listOf(typeOf<Parent<String>>()))
            addPlain(key, 0, typeOf<String>(), typeOf<Child>(), null) { (it[0] as Child).content }
            plainParameter(null, PARAMETER_INSTANCE)
            addPlain(key, FUNCTION_SETTER, typeOf<Unit>(), typeOf<Child>(), typeOf<String>()) {
                (it[0] as Child).content = it[1] as String
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
        }.buildFor(Child::class, ClassModifiers(CLASS_LINK_MEMBERS)) { installed }
    }

    @Test fun anUnboundSetterParameterCannotReplaceOnlyTheGetter() {
        val table = linked(incomplete = true)
        assertFalse(table.completeness.properties)
        val receiver = Child()
        val getter = table.functions.getValue(Child::content)
        val writer = table.setters.getValue(Child::content)
        assertEquals("original", getter.call(receiver))
        assertEquals(Unit, writer.call(receiver, "updated"))
        assertEquals("updated", getter.call(receiver))
    }

    @Test fun aResolvablePropertyReplacesBothCompiledAccessors() {
        val table = linked(incomplete = false)
        assertTrue(table.completeness.properties)
        val receiver = Child()
        val getter = table.functions.getValue(Child::content)
        val writer = table.setters.getValue(Child::content)
        assertEquals("installed:original", getter.call(receiver))
        assertEquals(Unit, writer.call(receiver, "updated"))
        assertEquals("installed:new:updated", getter.call(receiver))
    }
}
