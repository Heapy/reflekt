package io.heapy.reflekt.plugin

import io.heapy.reflekt.model.ParameterModifiers
import io.heapy.reflekt.plugin.analysis.indexRole
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import kotlin.reflect.KParameter
import kotlin.test.*

class ParameterLayoutTest {
    @OptIn(ExperimentalContextParameters::class)
    @Test fun everyPhysicalSlotHasADistinctRole() {
        val supported = listOf(
            IrParameterKind.DispatchReceiver to KParameter.Kind.INSTANCE,
            IrParameterKind.ExtensionReceiver to KParameter.Kind.EXTENSION_RECEIVER,
            IrParameterKind.Regular to KParameter.Kind.VALUE,
            IrParameterKind.Context to KParameter.Kind.CONTEXT,
        )
        assertEquals(IrParameterKind.entries.toSet(), supported.map { it.first }.toSet())
        for ((input, expected) in supported) {
            val role = input.indexRole
            assertEquals(expected, ParameterModifiers(role.bits).kind)
            assertEquals(expected == KParameter.Kind.VALUE || expected == KParameter.Kind.CONTEXT, role.named)
        }
    }
}
