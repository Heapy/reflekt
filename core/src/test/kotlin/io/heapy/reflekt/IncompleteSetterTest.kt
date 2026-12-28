package io.heapy.reflekt

import io.heapy.reflekt.metadata.linking.buildFor
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class IncompleteSetterTest {
    private open class Parent<T>(var content: T)
    private class Child : Parent<String>("original")
    private class Missing<U>

    private val frozen = kotlin.jvm.internal.MutablePropertyReference1Impl(
        Child::class.java, "content", "getContent()Ljava/lang/CharSequence;", 0,
    )
    private annotation class Origin(val source: String)

    private fun linked(
        incomplete: Boolean, changed: Boolean = false, complete: Boolean = true, bridge: Boolean = false,
    ): ClassMetadata {
        val missing = MetadataBuilder().apply { declare(Missing::class, "U", KVariance.INVARIANT) }.parameterType(0, false)
        val installed = buildMetadata {
            declare(Parent::class, "T", KVariance.INVARIANT)
            bounds(0, typeOf<Any?>())
            val slot = parameterType(0, false)
            val owner = classType(Parent::class, false, false, KTypeProjection.invariant(slot))
            val key = Parent<String>::content
            addPlain(key, FUNCTION_DECLARED, slot, owner, null) { "installed:" + (it[0] as Child).content }
            annotationType(Origin::class, "installed")
            getterAnnotations(listOf(Origin("get")))
            plainParameter(null, PARAMETER_INSTANCE)
            addPlain(key, FUNCTION_SETTER, typeOf<Unit>(), owner, if (incomplete) missing else slot) {
                (it[0] as Child).content = "new:" + it[1]
            }
            plainParameter(null, PARAMETER_INSTANCE)
            parameter("value", PARAMETER_VALUE, listOf(Origin("set")))
            if (complete) complete(COMPLETE_PROPERTIES)
        }
        return MetadataBuilder().apply {
            val key = if (changed) frozen else Child::content
            complete(if (changed) COMPLETE_PROPERTIES else COMPLETE_DECLARED_PROPERTIES)
            supertypes(listOf(typeOf<Parent<String>>()))
            addPlain(key, 0, typeOf<String>(), typeOf<Child>(), null) { (it[0] as Child).content }
            if (changed) inheritedFrom(0)
            annotationType(Origin::class, "compiled")
            getterAnnotations(listOf(Origin("oldGet")))
            plainParameter(null, PARAMETER_INSTANCE)
            addPlain(key, FUNCTION_SETTER, typeOf<Unit>(), typeOf<Child>(), typeOf<String>()) {
                (it[0] as Child).content = it[1] as String
            }
            plainParameter(null, PARAMETER_INSTANCE)
            parameter("value", PARAMETER_VALUE, listOf(Origin("oldSet")))
            if (bridge) {
                addPlain(Child::content, FUNCTION_INHERITED_BRIDGE, typeOf<String>(), typeOf<Child>(), null) { "bridge" }
                annotationType(Origin::class, "bridge")
                plainParameter(null, PARAMETER_INSTANCE)
            }
        }.buildFor(Child::class, linkingClass(CLASS_LINK_MEMBERS)) { installed }
    }

    @Test fun aChangedGetterDescriptorReplacesItsMetadataOnlyWithAProjectedAccessorPair() {
        for (complete in listOf(false, true)) for (incomplete in listOf(false, true)) {
            val table = linked(incomplete, changed = true, complete = complete)
            val chosen = if (incomplete) frozen else Child::content
            val getter = table.functions.values.single()
            val setter = table.setters.values.single()
            assertEquals(chosen, getter.reference)
            assertSame(getter.reference, setter.reference)
            assertEquals(listOf(Origin(if (incomplete) "oldGet" else "get")), getter.getterAnnotations)
            assertEquals(listOf(Origin(if (incomplete) "oldSet" else "set")), setter.parameters.last().annotations)
            val source = if (incomplete) "compiled" else "installed"
            assertEquals(setOf(chosen), table.annotationTypes!!.keys)
            assertEquals(listOf(source), table.annotationTypes.getValue(chosen).getValue(Origin::class))
            assertEquals(complete && !incomplete, table.knowsProperties)
            assertTrue(table.covers(ClassOperation.DECLARED_MEMBER_PROPERTIES, false))
            val receiver = Child()
            assertEquals(Unit, setter.call(receiver, "edited"))
            assertEquals(if (incomplete) "edited" else "installed:new:edited", getter.call(receiver))
        }
    }

    @Test fun anUnprojectableSetterCannotUseAFrozenBridgeAsEvidenceOfReplacement() {
        val table = linked(incomplete = true, changed = true, bridge = true)
        val receiver = Child()
        assertFalse(table.knowsProperties)
        assertEquals("bridge", table.functions.getValue(Child::content).call(receiver))
        assertEquals("original", table.functions.getValue(frozen).call(receiver))
        assertEquals(Unit, table.setters.getValue(frozen).call(receiver, "edited"))
        assertEquals("edited", receiver.content)
        assertEquals(listOf("compiled"), table.annotationTypes!!.getValue(frozen).getValue(Origin::class))
    }

    @Test fun anUnboundSetterParameterCannotReplaceOnlyTheGetter() {
        val table = linked(incomplete = true)
        assertFalse(table.knowsProperties)
        val receiver = Child()
        val getter = table.functions.getValue(Child::content)
        val writer = table.setters.getValue(Child::content)
        assertEquals("original", getter.call(receiver))
        assertEquals(Unit, writer.call(receiver, "updated"))
        assertEquals("updated", getter.call(receiver))
    }

    @Test fun aResolvablePropertyReplacesBothCompiledAccessors() {
        val table = linked(incomplete = false)
        assertTrue(table.knowsProperties)
        val receiver = Child()
        val getter = table.functions.getValue(Child::content)
        val writer = table.setters.getValue(Child::content)
        assertEquals("installed:original", getter.call(receiver))
        assertEquals(Unit, writer.call(receiver, "updated"))
        assertEquals("installed:new:updated", getter.call(receiver))
    }
}
