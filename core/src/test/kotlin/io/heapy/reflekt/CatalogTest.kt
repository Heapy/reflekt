package io.heapy.reflekt

import io.heapy.reflekt.index.Catalog
import kotlin.test.*

class CatalogTest {
    class User
    class Ambiguous

    @Test fun constructorAndMemberMetadataLoadIndependentlyOnce() {
        val loaded = mutableListOf<String>()
        val index = Catalog {
            addType(User::class, "", "", null, ClassModifiers.CONCRETE,
                constructors = { loaded += "constructors" }, details = { loaded += "members" })
            addType(Ambiguous::class, "", "", null, ClassModifiers.CONCRETE, constructors = null, details = {})
        }
        val user = index.types.getValue(User::class)
        assertTrue(loaded.isEmpty())
        assertSame(user.constructorDetails, user.constructorDetails)
        assertEquals(listOf("constructors"), loaded)
        assertSame(user.details, user.details)
        assertEquals(listOf("constructors", "members"), loaded)

        val shared = index.types.getValue(Ambiguous::class)
        assertSame(shared.details, shared.constructorDetails)
    }
}
