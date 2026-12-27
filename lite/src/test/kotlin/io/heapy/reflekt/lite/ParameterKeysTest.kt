package io.heapy.reflekt.lite

import kotlin.reflect.*
import kotlin.test.*

class ParameterKeysTest {
    private class Slot(private val owner: String) : KParameter {
        var comparisons = 0
        override val annotations = emptyList<Annotation>()
        override val index = 0
        override val isOptional = false
        override val isVararg = false
        override val kind = KParameter.Kind.VALUE
        override val name = "value"
        override val type = typeOf<String>()

        override fun hashCode() = owner.hashCode()
        override fun equals(other: Any?): Boolean {
            comparisons++
            return other is Slot && owner == other.owner
        }
    }

    @Test fun distinctVisiblePositionsCanRejectAnUnrelatedKeyBeforeInspectingItsOwner() {
        val first = Slot("first")
        val second = Slot("second")
        val receiver = ParameterAdapter(source = first, index = 0)
        val missing = ParameterAdapter(source = second, index = 1)
        val arguments = mapOf(receiver to "receiver")
        assertFalse(missing in arguments)
        assertEquals(0, first.comparisons + second.comparisons)

        val rebuilt = ParameterAdapter(source = Slot("first"), index = 0)
        assertEquals(receiver, rebuilt)
        assertEquals(receiver.hashCode(), rebuilt.hashCode())
        assertEquals("receiver", arguments[rebuilt])
        assertNotEquals(receiver, ParameterAdapter(source = second, index = 0))
        assertNotEquals(receiver, ParameterAdapter(source = first, index = 1))
    }
}
