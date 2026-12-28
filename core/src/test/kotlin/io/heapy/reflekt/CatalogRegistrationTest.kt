package io.heapy.reflekt

import io.heapy.reflekt.index.Catalog
import io.heapy.reflekt.index.CatalogBuilder
import kotlin.jvm.internal.FunctionReference
import kotlin.reflect.KDeclarationContainer
import kotlin.reflect.typeOf
import kotlin.test.*

class CatalogRegistrationTest {
    private class Synthetic : FunctionReference(0) {
        val events = mutableListOf<String>()
        override fun getOwner(): KDeclarationContainer? {
            events += "owner"
            return null
        }
        override fun getSignature(): String {
            events += "signature"
            return "custom()I"
        }
    }

    @Test fun nullOwnerAndEvaluationOrderArePreservedForSyntheticFacades() {
        val ref = Synthetic()
        val file = CatalogBuilder()
        repeat(2) { file.addFunction(ref, "", typeOf<() -> Int>(), {}, false, true) }
        file.close(true)
        val catalog = Catalog { include(file) }
        assertEquals(List(2) { listOf("owner", "signature", "owner") }.flatten(), ref.events)
        val complete = catalog.functions.filter { it.completeFacade }
        assertEquals(2, complete.size)
        assertTrue(complete.all { it.function === ref && it.facade == null && it.signature == null })
        assertEquals(setOf("custom()I"), catalog.topLevel.values.single().keys)
    }
}
