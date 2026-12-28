package io.heapy.reflekt.plugin

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.recognition.*
import kotlin.test.*

class OperationRegistryTest {
    private val entries = OperationRegistry.entries

    @Test fun inventoryKeysAreUniqueAndSafeForTablesAndReports() {
        val keys = entries.map { it.key() }
        assertEquals(entries.size, keys.toSet().size)
        for (key in keys) {
            assertEquals(9, key.split('|').size)
            assertFalse(key.any { it in "\t\r\n\"<&>" }, key)
        }
    }

    @Test fun everyClassQueryHasAKotlinSignature() {
        val kotlin = entries.filter { it.surface == Surface.KOTLIN }
        val registered = kotlin.mapNotNull { (it.rule as? Rule.ClassQuery)?.operation }
        assertEquals(ClassOperation.entries.toSet(), registered.toSet())
        assertEquals(ClassOperation.entries.size, registered.size)
    }

    @Test fun overloadsKeepTheirReceiverAndTypeParameters() {
        val mappings = entries.filter { it.signature.name == "kotlinFunction" }
        val functions = mappings.filter { it.surface == Surface.LITE }
        val platform = mappings.filter { it.surface == Surface.KOTLIN }
        assertEquals(2, platform.size)
        assertTrue(platform.all { it.rule == Rule.Unsupported })
        assertEquals(setOf("java.lang.reflect.Method", "java.lang.reflect.Constructor"),
            functions.map { it.signature.receiver }.toSet())
        assertEquals(2, functions.map { it.rule }.distinct().size)
        for (name in listOf("properties", "methods")) {
            val methods = entries.filter { it.signature.name == name && it.surface == Surface.DSL }
            assertIs<Rule.Catalog>(methods.single { it.signature.typeParameters == 0 }.rule)
            assertIs<Rule.ClassQuery>(methods.single { it.signature.typeParameters == 1 }.rule)
        }
    }

    @Test fun parameterAnnotationsReadIndexedValuesWithoutClaimingArbitraryElements() {
        fun annotations(receiver: String) = entries.singleOrNull {
            it.signature.receiver == "kotlin.reflect.$receiver" && it.signature.name == "annotations"
        }?.rule
        assertEquals(Rule.Standard, annotations("KParameter"))
        assertEquals(Rule.Unsupported, annotations("KAnnotatedElement"))
    }

    @Test fun unrelatedSameNameAndWrongSignaturesDoNotMatch() {
        for (entry in entries) {
            val sig = entry.signature
            assertEquals(entry, OperationRegistry.match(sig))
            assertNull(OperationRegistry.match(sig.copy(container = "sample.Test")))
            assertNull(OperationRegistry.match(sig.copy(receiver = "sample.Test")))
            assertNull(OperationRegistry.match(sig.copy(parameters = sig.parameters + BOOLEAN)))
            assertNull(OperationRegistry.match(sig.copy(form = if (sig.form == Form.GET) Form.FUNCTION else Form.GET)))
            assertNull(OperationRegistry.match(sig.copy(suspending = !sig.suspending)))
            assertNull(OperationRegistry.match(sig.copy(result = "sample.Test")))
        }
    }
}
