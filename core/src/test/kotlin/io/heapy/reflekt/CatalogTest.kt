package io.heapy.reflekt

import io.heapy.reflekt.index.Catalog
import io.heapy.reflekt.model.ClassModifiers
import kotlin.test.*

class CatalogTest {
    class User
    class Ambiguous

    @Test fun compactNamesKeepOrderAndSkipEmptySegments() {
        val index = Catalog {
            addType(User::class, "a.Info", "", null, 0, null) {}
            addType(Ambiguous::class, "\r\na.Info\n\nb.Tag\r", "x.Parent\ny.Base", null, 0, null) {}
        }
        val single = index.types.getValue(User::class)
        val many = index.types.getValue(Ambiguous::class)
        assertEquals(listOf("a.Info"), single.annotations)
        assertTrue(single.ancestors.isEmpty())
        assertEquals(listOf("a.Info", "b.Tag"), many.annotations)
        assertEquals(listOf("x.Parent", "y.Base"), many.ancestors)
        assertFails { (many.annotations as MutableList<*>).clear() }
    }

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
