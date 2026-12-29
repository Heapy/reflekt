package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.generation.initializationEntryName
import kotlin.test.*

class FileInitializationTest {
    private val base = "\$reflekt\$initialize"
    private val part = "\$Shared__SourceKt"

    @Test fun theFirstAvailableNameAvoidsMethodsPartNamesAndSyntheticAccessors() {
        val occupied = setOf(base, "${base}_$part", "access\$${base}__")
        assertEquals("${base}___", initializationEntryName(occupied, part))
        assertEquals("${base}_", initializationEntryName(occupied, ""))
        assertEquals(base, initializationEntryName(setOf("${base}_", "$base\$Other"), part))
        assertEquals(base, initializationEntryName(emptySet(), ""))
    }

    @Test fun anInconsistentNameTableFailsWithinItsCardinalityBound() {
        val seen = mutableListOf<String>()
        val occupied = object : Set<String> by setOf(base) {
            override fun contains(element: String): Boolean {
                if (seen.size >= 2) fail("Unbounded search after $seen")
                seen += element
                return true
            }
        }
        assertFailsWith<IllegalStateException> { initializationEntryName(occupied, part) }
        assertEquals(listOf(base, "${base}_"), seen)
    }
}
