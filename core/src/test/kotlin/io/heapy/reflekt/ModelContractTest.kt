package io.heapy.reflekt

import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.invocation.ErasedParameter
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

private class KeyOwner(var left: String, val right: Int)

class ModelContractTest {
    @Test fun functionModifiersOccupyIndependentSlots() {
        val fields = listOf(
            FUNCTION_FINAL to FunctionModifiers::isFinal, FUNCTION_OPEN to FunctionModifiers::isOpen,
            FUNCTION_ABSTRACT to FunctionModifiers::isAbstract, FUNCTION_CONSTRUCTOR to FunctionModifiers::isConstructor,
            FUNCTION_PRIMARY to FunctionModifiers::isPrimary, FUNCTION_DECLARED to FunctionModifiers::isDeclared,
            FUNCTION_STATIC to FunctionModifiers::isStatic, FUNCTION_DELEGATED_DEFAULTS to FunctionModifiers::delegatesDefaults,
            FUNCTION_SETTER to FunctionModifiers::isSetter, FUNCTION_EXTENSION to FunctionModifiers::isExtension,
            FUNCTION_SUSPEND to FunctionModifiers::isSuspend, FUNCTION_INLINE to FunctionModifiers::isInline,
            FUNCTION_OPERATOR to FunctionModifiers::isOperator, FUNCTION_INFIX to FunctionModifiers::isInfix,
            FUNCTION_EXTERNAL to FunctionModifiers::isExternal, FUNCTION_LATEINIT to FunctionModifiers::isLateinit,
            FUNCTION_CONST to FunctionModifiers::isConst,
        )
        for ((index, field) in fields.withIndex()) {
            val value = FunctionModifiers(field.first or FUNCTION_PROTECTED)
            assertEquals(KVisibility.PROTECTED, value.visibility)
            assertEquals(listOf(index), fields.indices.filter { fields[it].second(value) })
        }
    }

    @Test fun emitterDistinguishesStoredCollectionsFromFlagsAndStaticQueries() {
        val separate = setOf(
            ClassOperation.VISIBILITY, ClassOperation.OBJECT_INSTANCE, ClassOperation.CREATE_INSTANCE,
            ClassOperation.STATIC_FUNCTIONS, ClassOperation.STATIC_PROPERTIES,
        )
        for (operation in ClassOperation.entries) {
            assertEquals(operation in setOf(
                ClassOperation.ANNOTATIONS, ClassOperation.TYPE_PARAMETERS, ClassOperation.STAR_PROJECTED_TYPE,
                ClassOperation.SUPERTYPES, ClassOperation.ALL_SUPERTYPES, ClassOperation.SUPERCLASSES,
                ClassOperation.ALL_SUPERCLASSES, ClassOperation.NESTED_CLASSES, ClassOperation.SEALED_SUBCLASSES,
                ClassOperation.COMPANION_OBJECT,
            ), operation.stored, operation.name)
            assertEquals(operation !in separate && operation.modifier == 0, operation.emittedByMembers, operation.name)
            assertEquals(operation.kotlinName.startsWith("static"), operation.statics, operation.name)
        }
    }

    @Test fun completenessRequiresEachRequestedMemberCategory() {
        for (mask in listOf(0, COMPLETE_FUNCTIONS, COMPLETE_PROPERTIES, COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)) {
            val available = Completeness(mask)
            val functions = available.functions
            val properties = available.properties
            assertEquals(functions && properties, available.members)
            assertEquals(functions && properties, available.covers(ClassOperation.MEMBERS, false))
            assertEquals(functions, available.covers(ClassOperation.DECLARED_FUNCTIONS, true))
            assertEquals(properties, available.covers(ClassOperation.DECLARED_MEMBER_PROPERTIES, true))
            assertFalse(available.covers(ClassOperation.MEMBERS, true))
        }
    }

    @Test fun parametersAreStableAcrossRebuiltTablesAndDistinctAcrossOwnersAndSlots() {
        fun key(owner: KCallable<*>, slot: Int, setter: Boolean = false) = ParameterMetadata(
            slot, if (slot == 0) null else "value", if (slot == 0) typeOf<KeyOwner>() else typeOf<String>(),
            if (slot == 0) PARAMETER_INSTANCE else PARAMETER_VALUE, emptyList(), owner, setter,
        )
        val receiver = key(KeyOwner::left, 0)
        val rebuilt = key(KeyOwner::left, 0)
        val other = key(KeyOwner::right, 0)
        val setter = key(KeyOwner::left, 0, setter = true)
        val argument = key(KeyOwner::left, 1, setter = true)
        val slots = mapOf(receiver to 1, other to 2, setter to 3, argument to 4)
        assertEquals(4, slots.size)
        assertEquals(1, slots[rebuilt])
        assertEquals(receiver, rebuilt)
        assertEquals(receiver.hashCode(), rebuilt.hashCode())
        assertNotEquals(receiver.hashCode(), other.hashCode())
        assertNotEquals(setter.hashCode(), argument.hashCode())
        assertNotEquals<Any>(receiver, KeyOwner::left)
        assertEquals("INSTANCE", receiver.toString())
        assertEquals("value", argument.toString())
        assertEquals(KParameter.Kind.VALUE, argument.kind)
        assertEquals(emptyList(), argument.annotations)
    }

    @Test fun substitutedJvmSlotsCanHaveDistinctDirectAndDefaultErasures() {
        val parameter = ErasedParameter(1, "value", typeOf<String>(), PARAMETER_VALUE,
            emptyList(), KeyOwner::left, true, CharSequence::class.java, Any::class.java)
        assertEquals(typeOf<String>(), parameter.type)
        assertEquals(CharSequence::class.java, parameter.direct)
        assertEquals(Any::class.java, parameter.defaults)
    }

    @Test fun missingParameterAnnotationsUseTheReferenceAndAnExplicitEmptyTableDoesNot() {
        val parameter = ParameterMetadata(0, null, typeOf<KeyOwner>(), PARAMETER_INSTANCE,
            listOf(Deprecated("old")), KeyOwner::left, false)
        val owner = object : KProperty1<KeyOwner, String> by KeyOwner::left {
            override val parameters = listOf(parameter)
        }
        fun slot(values: List<Annotation>?) = ParameterMetadata(0, null, typeOf<KeyOwner>(),
            PARAMETER_INSTANCE, values, owner, false)
        assertEquals(listOf<Annotation>(Deprecated("old")), slot(null).annotations)
        assertEquals(emptyList(), slot(emptyList()).annotations)
    }
}
