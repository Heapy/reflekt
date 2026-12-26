package io.heapy.reflekt

import io.heapy.reflekt.access.PublicAccess
import kotlin.test.*

class PublicAccessTest {
    private class Receiver {
        fun read() = "ok"
    }

    @Test fun equalReferencesCanHaveIndependentAccessFlags() {
        val receiver = Receiver()
        val first = receiver::read
        val second = receiver::read
        assertNotSame(first, second)
        assertEquals(first, second)
        val flags = PublicAccess()
        flags[first] = true
        assertTrue(flags[first])
        assertFalse(flags[second])
        flags[second] = true
        flags[first] = false
        assertFalse(flags[first])
        assertTrue(flags[second])
    }
}
