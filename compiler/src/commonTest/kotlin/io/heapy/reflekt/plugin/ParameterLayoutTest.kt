package io.heapy.reflekt.plugin

import io.heapy.reflekt.model.ParameterModifiers
import io.heapy.reflekt.plugin.analysis.indexRole
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import kotlin.reflect.KParameter
import kotlin.test.*

class ParameterLayoutTest {
    @Test fun onlyEncodableRolesEnterTheIndex() {
        val supported = listOf(
            IrParameterKind.DispatchReceiver to KParameter.Kind.INSTANCE,
            IrParameterKind.ExtensionReceiver to KParameter.Kind.EXTENSION_RECEIVER,
            IrParameterKind.Regular to KParameter.Kind.VALUE,
        )
        for ((input, expected) in supported) {
            val role = assertNotNull(input.indexRole)
            assertEquals(expected, ParameterModifiers(role.bits).kind)
            assertEquals(expected == KParameter.Kind.VALUE, role.named)
        }
        assertNull(IrParameterKind.Context.indexRole)
    }
}
