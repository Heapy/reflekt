package mixed

import io.heapy.reflekt.portable.Catalog
import io.heapy.reflekt.portable.catalogOf
import kotlin.test.*

interface Names : List<String>
interface MutableNames : MutableList<String>
interface Labels : Map.Entry<String, String>
interface Letters : CharSequence

class CombinedTest {
    @Test fun literalAndStoredFiltersAgreeOnJvmClassIdentity() {
        val stored = catalogOf(Names::class, MutableNames::class, List::class, MutableList::class)
        val expected = listOf(Names::class, MutableNames::class)
        assertEquals(expected, stored.subtypesOf(MutableList::class).map { it.type })
        assertEquals(expected, stored.subtypesOf(List::class).map { it.type })
        val mutable = catalogOf(Names::class, MutableNames::class, List::class, MutableList::class)
            .subtypesOf(MutableList::class)
        val readOnly = catalogOf(Names::class, MutableNames::class, List::class, MutableList::class)
            .subtypesOf(List::class)
        assertEquals(expected, mutable.map { it.type })
        assertEquals(expected, readOnly.map { it.type })
        val nested = catalogOf(Labels::class).subtypesOf(MutableMap.MutableEntry::class)
        assertEquals(listOf(Labels::class), nested.map { it.type })
        val mapped = catalogOf(Letters::class).subtypesOf(java.lang.CharSequence::class)
        assertEquals(listOf(Letters::class), mapped.map { it.type })
    }

    @Test fun bothExtensionsRunOnTheJvmCompilation() {
        val source = Catalog::class.java.protectionDomain.codeSource.location
        assertTrue(source.path.substringAfterLast('/').startsWith("reflekt-portable-jvm-"), source.toString())
        val loader = Common::class.java.classLoader
        assertNull(loader.getResource("kotlin/reflect/full/KClasses.class"))
        assertNull(loader.getResource("kotlinx/reflect/lite/KClass.class"))
        assertEquals(Common::class, shared()["mixed.Common"]?.type)
        assertEquals(42, build(Common::class).number)
        assertEquals("JVM", build(Platform::class).name)
    }
}
