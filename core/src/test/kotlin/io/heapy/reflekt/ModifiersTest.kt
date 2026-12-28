package io.heapy.reflekt

import io.heapy.reflekt.model.*
import io.heapy.reflekt.metadata.buildMetadata
import kotlin.reflect.KParameter
import kotlin.reflect.KVisibility
import kotlin.test.*

class ModifiersTest {
    @Test fun anEmptyTableIsDifferentFromUnavailableMetadata() {
        val unavailable = buildMetadata {}
        assertNull(unavailable.annotations)
        assertFalse(unavailable.knowsMembers)
        fun table(functions: Boolean) = buildMetadata {
            annotations(emptyList())
            companionObject(null)
            complete(COMPLETE_PROPERTIES)
            if (functions) complete(COMPLETE_FUNCTIONS)
        }
        val metadata = table(functions = false)
        assertTrue(metadata.knowsCompanion)
        assertNull(metadata.companionObject)
        assertEquals(emptyList(), metadata.annotations)
        assertTrue(metadata.covers(ClassOperation.MEMBER_PROPERTIES, fallback = false))
        assertFalse(metadata.covers(ClassOperation.MEMBER_PROPERTIES, fallback = true))
        assertTrue(metadata.covers(ClassOperation.DECLARED_MEMBER_PROPERTIES, fallback = true))
        assertFalse(metadata.knowsMembers)
        val combined = table(functions = true)
        assertTrue(combined.knowsMembers)
        assertFalse(combined.knowsConstructors)
    }

    @Test fun missingParentsAllowLocalRowsButPreventSharingAcrossContexts() {
        fun available(mask: Int) = buildMetadata { complete(mask) }
        val complete = COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES
        assertTrue(available(complete).stableMembers)
        assertFalse(available(COMPLETE_PROPERTIES).stableMembers)
        assertFalse(available(COMPLETE_FUNCTIONS).stableMembers)
        val inherited = available(complete or UNINDEXED_PARENT)
        assertTrue(inherited.knowsMembers)
        assertFalse(inherited.stableMembers)
    }

    @Test fun classOperationsSelectTheSameMembersInBothPaths() {
        assertEquals(ClassOperation.entries.size, ClassOperation.entries.distinctBy { it.kotlinName }.size)
        assertNull(ClassOperation.MEMBERS.extensions)
        assertNull(ClassOperation.FUNCTIONS.extensions)
        assertEquals(true, ClassOperation.MEMBER_EXTENSION_FUNCTIONS.extensions)
        assertEquals(false, ClassOperation.MEMBER_PROPERTIES.extensions)
        assertTrue(ClassOperation.DECLARED_MEMBERS.declaredOnly)
        assertTrue(ClassOperation.MEMBERS.properties && ClassOperation.MEMBERS.functions)
        assertTrue(ClassOperation.STATIC_PROPERTIES.properties && ClassOperation.STATIC_PROPERTIES.statics)
        assertFalse(ClassOperation.STATIC_PROPERTIES.selectsMembers)
        assertFalse(ClassOperation.CONSTRUCTORS.selectsMembers)
        assertTrue(ClassOperation.DECLARED_MEMBER_EXTENSION_FUNCTIONS.functions)
        assertFalse(ClassOperation.DECLARED_MEMBER_EXTENSION_FUNCTIONS.properties)
    }

    @Test fun visibilitySurvivesEveryCallableFlag() {
        val visibility = listOf(KVisibility.PUBLIC, KVisibility.PROTECTED, KVisibility.INTERNAL, KVisibility.PRIVATE)
        for ((bits, expected) in visibility.withIndex()) {
            val flags = functionWithFlags(bits or FUNCTION_INLINE or FUNCTION_SUSPEND or
                FUNCTION_EXTENSION or FUNCTION_DECLARED)
            assertEquals(expected, flags.visibility)
            assertTrue(flags.isInline && flags.isSuspend && flags.isExtension && flags.isDeclared)
            assertFalse(flags.isConstructor || flags.isConst || flags.isSetter)
        }
    }

    @OptIn(ExperimentalContextParameters::class)
    @Test fun parameterShapeAndDefaultAreIndependent() {
        val optional = parameterWithFlags(PARAMETER_VALUE or PARAMETER_OPTIONAL)
        val vararg = parameterWithFlags(PARAMETER_VALUE or PARAMETER_VARARG)
        assertEquals(KParameter.Kind.VALUE, optional.kind)
        assertTrue(optional.isOptional && !optional.isVararg)
        assertTrue(vararg.isVararg && !vararg.isOptional)
        assertEquals(KParameter.Kind.EXTENSION_RECEIVER, parameterWithFlags(PARAMETER_EXTENSION).kind)
        assertEquals(KParameter.Kind.INSTANCE, parameterWithFlags(PARAMETER_INSTANCE).kind)
        assertEquals(KParameter.Kind.CONTEXT, parameterWithFlags(PARAMETER_CONTEXT).kind)
    }
}
