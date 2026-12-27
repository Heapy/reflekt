package io.heapy.reflekt

import io.heapy.reflekt.resolution.publicGrant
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
        publicGrant(first, 0)[first] = true
        assertTrue(publicGrant(first, 0)[first])
        assertFalse(publicGrant(second, 0)[second])
        publicGrant(second, 0)[second] = true
        publicGrant(first, 0)[first] = false
        assertFalse(publicGrant(first, 0)[first])
        assertTrue(publicGrant(second, 0)[second])
    }
}
