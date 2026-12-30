package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.buildFor
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.types.graph.TypeLookup
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.invocation.MethodVariables
import io.heapy.reflekt.invocation.ParameterMetadata
import io.heapy.reflekt.invocation.ErasedParameter
import io.heapy.reflekt.model.*
import io.heapy.reflekt.metadata.buildMetadata
import kotlin.reflect.*
import kotlin.test.*

internal fun MetadataBuilder.buildFor(type: KClass<*>, owner: TypeEntry, lookup: TypeLookup) =
    buildFor(type, owner, lookup, lookup)

internal fun linkingClass(flags: Int): TypeEntry =
    TypeEntry(Any::class, emptyList(), emptyList(), null, flags, null) { error("Opened the class being linked") }

private class KeyOwner(var left: String, val right: Int) {
    fun read() = right
}

internal fun functionWithFlags(bits: Int) = GeneratedFunction(
    KeyOwner::read, typeOf<(KeyOwner) -> Int>(), bits, emptyList(), MethodVariables.Empty, { (it[0] as KeyOwner).read() },
    listOf(parameterWithFlags(PARAMETER_INSTANCE)), emptyList(), null,
)

internal fun parameterWithFlags(bits: Int) =
    ParameterMetadata(0, null, typeOf<KeyOwner>(), bits, emptyList(), KeyOwner::read, false)

class ModelContractTest {
    @Test fun functionModifiersOccupyIndependentSlots() {
        val fields = listOf(
            FUNCTION_FINAL to GeneratedFunction::isFinal, FUNCTION_OPEN to GeneratedFunction::isOpen,
            FUNCTION_ABSTRACT to GeneratedFunction::isAbstract, FUNCTION_CONSTRUCTOR to GeneratedFunction::isConstructor,
            FUNCTION_PRIMARY to GeneratedFunction::isPrimary, FUNCTION_DECLARED to GeneratedFunction::isDeclared,
            FUNCTION_STATIC to GeneratedFunction::isStatic, FUNCTION_DELEGATED_DEFAULTS to GeneratedFunction::delegatesDefaults,
            FUNCTION_SETTER to GeneratedFunction::isSetter, FUNCTION_EXTENSION to GeneratedFunction::isExtension,
            FUNCTION_SUSPEND to GeneratedFunction::isSuspend, FUNCTION_INLINE to GeneratedFunction::isInline,
            FUNCTION_OPERATOR to GeneratedFunction::isOperator, FUNCTION_INFIX to GeneratedFunction::isInfix,
            FUNCTION_EXTERNAL to GeneratedFunction::isExternal, FUNCTION_LATEINIT to GeneratedFunction::isLateinit,
            FUNCTION_CONST to GeneratedFunction::isConst,
            FUNCTION_METHOD_ANNOTATIONS to GeneratedFunction::hasMethodAnnotations,
            FUNCTION_INHERITED_BRIDGE to GeneratedFunction::hasInheritedBridge,
            FUNCTION_INTERNAL_GETTER to GeneratedFunction::hasInternalGetter,
            FUNCTION_CHECKED_BODY to GeneratedFunction::checkedBody,
            FUNCTION_MARKED_RETURN to GeneratedFunction::hasMarkedReturn,
        )
        for ((index, field) in fields.withIndex()) {
            val value = functionWithFlags(field.first or FUNCTION_PROTECTED)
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
            val available = buildMetadata { complete(mask) }
            val functions = available.knowsFunctions
            val properties = available.knowsProperties
            assertEquals(functions && properties, available.knowsMembers)
            assertEquals(functions && properties, available.covers(ClassOperation.MEMBERS, false))
            assertEquals(functions, available.covers(ClassOperation.DECLARED_FUNCTIONS, true))
            assertEquals(properties, available.covers(ClassOperation.DECLARED_MEMBER_PROPERTIES, true))
            assertFalse(available.covers(ClassOperation.MEMBERS, true))
        }
    }

    @Test fun inheritedDeclaredAndStaticCoverageAreIndependent() {
        for (mask in 0..511) {
            val table = buildMetadata { complete(mask) }
            fun present(bit: Int) = mask and bit != 0
            assertEquals(present(COMPLETE_CONSTRUCTORS), table.knowsConstructors)
            assertEquals(present(COMPLETE_PRIMARY), table.knowsPrimary)
            assertEquals(present(COMPLETE_COMPANION), table.knowsCompanion)
            assertEquals(present(COMPLETE_STATICS), table.knowsStatics)
            val functions = present(COMPLETE_FUNCTIONS)
            val properties = present(COMPLETE_PROPERTIES)
            val declaredFunctions = functions || present(COMPLETE_DECLARED_FUNCTIONS)
            val declaredProperties = properties || present(COMPLETE_DECLARED_PROPERTIES)
            assertEquals(functions && properties && !present(UNINDEXED_PARENT), table.stableMembers)
            for (fallback in listOf(false, true)) {
                assertEquals(declaredFunctions, table.covers(ClassOperation.DECLARED_FUNCTIONS, fallback))
                assertEquals(declaredProperties, table.covers(ClassOperation.DECLARED_MEMBER_PROPERTIES, fallback))
                assertEquals(declaredFunctions && declaredProperties, table.covers(ClassOperation.DECLARED_MEMBERS, fallback))
                assertEquals(!fallback && functions, table.covers(ClassOperation.MEMBER_FUNCTIONS, fallback))
                assertEquals(!fallback && properties, table.covers(ClassOperation.MEMBER_PROPERTIES, fallback))
                assertEquals(!fallback && functions && properties, table.covers(ClassOperation.MEMBERS, fallback))
            }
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
