package io.heapy.reflekt

import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.Completeness
import io.heapy.reflekt.model.FunctionModifiers
import io.heapy.reflekt.model.MemberKind
import io.heapy.reflekt.model.ParameterModifiers
import kotlin.reflect.KParameter
import kotlin.reflect.KVisibility
import kotlin.test.*

class ModifiersTest {
    @Test fun anEmptyTableIsDifferentFromUnavailableMetadata() {
        val metadata = MetadataBuilder()
        assertNull(metadata.annotations)
        assertFalse(metadata.completeness.members)
        metadata.annotations(emptyList())
        metadata.companionObject(null)
        metadata.complete(Completeness.PROPERTIES)
        assertTrue(metadata.completeness.companion)
        assertNull(metadata.companionObject)
        assertEquals(emptyList(), metadata.annotations)
        assertTrue(metadata.completeness.covers(MemberKind.PROPERTIES))
        assertFalse(metadata.completeness.members)
        metadata.complete(Completeness.FUNCTIONS)
        assertTrue(metadata.completeness.members)
        assertFalse(metadata.completeness.constructors)
    }

    @Test fun classOperationsSelectTheSameMembersInBothPaths() {
        assertEquals(ClassOperation.entries.size, ClassOperation.entries.distinctBy { it.kotlinName }.size)
        assertNull(ClassOperation.MEMBERS.extensions)
        assertNull(ClassOperation.FUNCTIONS.extensions)
        assertEquals(true, ClassOperation.MEMBER_EXTENSION_FUNCTIONS.extensions)
        assertEquals(false, ClassOperation.MEMBER_PROPERTIES.extensions)
        assertTrue(ClassOperation.DECLARED_MEMBERS.declaredOnly)
    }

    @Test fun visibilitySurvivesEveryCallableFlag() {
        val visibility = listOf(KVisibility.PUBLIC, KVisibility.PROTECTED, KVisibility.INTERNAL, KVisibility.PRIVATE)
        for ((bits, expected) in visibility.withIndex()) {
            val flags = FunctionModifiers(bits or FunctionModifiers.INLINE or FunctionModifiers.SUSPEND or
                FunctionModifiers.EXTENSION or FunctionModifiers.DECLARED)
            assertEquals(expected, flags.visibility)
            assertTrue(flags.isInline && flags.isSuspend && flags.isExtension && flags.isDeclared)
            assertFalse(flags.isConstructor || flags.isConst || flags.isSetter)
        }
    }

    @Test fun parameterShapeAndDefaultAreIndependent() {
        val optional = ParameterModifiers(ParameterModifiers.VALUE or ParameterModifiers.OPTIONAL)
        val vararg = ParameterModifiers(ParameterModifiers.VALUE or ParameterModifiers.VARARG)
        assertEquals(KParameter.Kind.VALUE, optional.kind)
        assertTrue(optional.isOptional && !optional.isVararg)
        assertTrue(vararg.isVararg && !vararg.isOptional)
        assertEquals(KParameter.Kind.EXTENSION_RECEIVER, ParameterModifiers(ParameterModifiers.EXTENSION).kind)
        assertEquals(KParameter.Kind.INSTANCE, ParameterModifiers(ParameterModifiers.INSTANCE).kind)
        assertFailsWith<IllegalStateException> { ParameterModifiers(3).kind }
    }
}
