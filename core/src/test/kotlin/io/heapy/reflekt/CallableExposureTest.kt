package io.heapy.reflekt

import io.heapy.reflekt.metadata.linking.buildFor
import io.heapy.reflekt.access.expose
import io.heapy.reflekt.access.hasAccessGrant
import io.heapy.reflekt.invocation.sharedProperty
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.setIndexedAccessible
import kotlin.jvm.functions.FunctionN
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.MutablePropertyReference1Impl
import kotlin.reflect.*
import kotlin.test.*

class CallableExposureTest {
    private open class Parent {
        var value = 11
            protected set
        fun change(input: Int) { value = input }
        fun sum(first: Int, second: Int) = value + first + second
    }
    private class Child : Parent()

    private fun linked(table: ClassMetadata) = MetadataBuilder().apply {
        complete(COMPLETE_DECLARED_PROPERTIES or COMPLETE_DECLARED_FUNCTIONS)
        supertypes(listOf(typeOf<Parent>()))
    }.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { table }

    // Equivalent JVM property keys need not advertise the same getter/setter interface.
    private fun guardedProperty(): ClassMetadata {
        val read = sharedProperty(Parent::class, "value", "getValue()I", Parent::value)
        val write = MutablePropertyReference1Impl(Parent::class.java, "value", "getValue()I", 0)
        assertFalse(read is KMutableProperty<*>)
        assertEquals<KProperty<*>>(read, write)
        assertEquals<KProperty<*>>(write, read)
        return buildMetadata {
            typeParameters(emptyList())
            add(read, typeOf<(Parent) -> Int>(), FUNCTION_DECLARED, emptyList()) { (it[0] as Parent).value }
            plainParameter(null, PARAMETER_INSTANCE)
            add(write, typeOf<(Parent, Int) -> Unit>(), FUNCTION_SETTER or FUNCTION_PROTECTED, emptyList()) {
                (it[0] as Parent).change(it[1] as Int)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("value", PARAMETER_VALUE)
            complete(COMPLETE_PROPERTIES)
        }
    }

    @Test fun anEqualReadOnlyKeyStillFindsItsGuardedWriter() {
        checkSetter(guardedProperty(), Parent())
    }

    @Test fun anInheritedGetterKeepsTheInstalledWriter() {
        checkSetter(linked(guardedProperty()), Child())
    }

    private fun checkSetter(table: ClassMetadata, receiver: Parent) {
        val reference = table.functions.values.single().reference
        assertTrue(table.knowsProperties)
        assertFalse(reference is KMutableProperty<*>)
        val handle = assertIs<KMutableProperty1<*, *>>(table.expose(reference))
        assertTrue(hasAccessGrant(handle))
        assertEquals(11, handle.call(receiver))
        assertFailsWith<IllegalAccessException> { handle.setter.call(receiver, 13) }
        setIndexedAccessible(handle.setter, true)
        assertSame(Unit, handle.setter.call(receiver, 17))
        assertEquals(17, receiver.value)
        val fresh = assertIs<KMutableProperty1<*, *>>(table.expose(reference))
        assertFailsWith<IllegalAccessException> { fresh.setter.call(receiver, 19) }
        assertEquals(17, fresh.call(receiver))
        setIndexedAccessible(handle.setter, false)
        assertFailsWith<IllegalAccessException> { handle.setter.call(receiver, 23) }
        assertEquals(17, receiver.value)
    }

    @Test fun anInheritedSyntheticMethodKeepsItsExecutableView() {
        val table = linked(buildMetadata {
            typeParameters(emptyList())
            add(Parent::sum, typeOf<(Parent, Int, Int) -> Int>(), FUNCTION_DECLARED, emptyList()) {
                (it[0] as Parent).sum(it[1] as Int, it[2] as Int)
            }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("first", PARAMETER_VALUE)
            plainParameter("second", PARAMETER_VALUE)
            complete(COMPLETE_FUNCTIONS)
        })
        val key = table.functions.values.single().reference
        assertSame<Class<*>>(FunctionReferenceImpl::class.java, key.javaClass)
        val handle = table.expose(key)
        assertNotSame(key, handle)
        assertEquals(18, handle.call(Child(), 2, 5))
    }

    @Test fun aWideFunctionKeepsItsExecutableView() {
        val table = buildMetadata {
            val shape = typeOf<(
                Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int,
                Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int,
            ) -> Int>()
            add(::sum23, shape, 0, emptyList()) {
                it.sumOf { arg -> arg as Int }
            }
            repeat(23) { plainParameter("p$it", PARAMETER_VALUE) }
        }
        val key = table.functions.values.single().reference
        assertIs<FunctionN<*>>(key)
        val handle = table.expose(key)
        assertNotSame(key, handle)
        assertEquals(276, handle.call(*Array(23) { it + 1 }))
    }
}

private fun sum23(
    p0: Int, p1: Int, p2: Int, p3: Int, p4: Int, p5: Int,
    p6: Int, p7: Int, p8: Int, p9: Int, p10: Int, p11: Int,
    p12: Int, p13: Int, p14: Int, p15: Int, p16: Int, p17: Int,
    p18: Int, p19: Int, p20: Int, p21: Int, p22: Int,
) = p0 + p1 + p2 + p3 + p4 + p5 + p6 + p7 + p8 + p9 + p10 + p11 + p12 +
    p13 + p14 + p15 + p16 + p17 + p18 + p19 + p20 + p21 + p22
