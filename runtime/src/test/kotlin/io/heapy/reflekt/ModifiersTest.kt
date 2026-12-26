package io.heapy.reflekt

import kotlin.reflect.KParameter
import kotlin.reflect.KVisibility
import kotlin.test.*

class ModifiersTest {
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
