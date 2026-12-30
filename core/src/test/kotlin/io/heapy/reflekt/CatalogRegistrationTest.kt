package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.Catalog
import io.heapy.reflekt.index.CatalogBuilder
import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.Lookup
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.topLevelKey
import io.heapy.reflekt.resolution.resolveCallable
import kotlin.jvm.internal.FunctionReference
import kotlin.jvm.internal.PropertyReference0
import kotlin.reflect.KCallable
import kotlin.reflect.KDeclarationContainer
import kotlin.reflect.KFunction
import kotlin.reflect.KProperty0
import kotlin.reflect.typeOf
import kotlin.test.*

class CatalogRegistrationTest {
    private class Facade : KDeclarationContainer {
        override val members: Collection<KCallable<*>> get() = emptyList()
        var onHash: (() -> Unit)? = null
        var onCompare: (() -> Unit)? = null
        override fun equals(other: Any?): Boolean {
            onCompare?.invoke()
            return this === other
        }
        override fun hashCode(): Int {
            val callback = onHash
            onHash = null
            callback?.invoke()
            return 17
        }
    }

    private class Top(private val source: Facade, private val label: String) : FunctionReference(0) {
        override fun getOwner() = source
        override val name get() = label
        override fun getSignature() = "$label()Ljava/lang/String;"
    }

    @Test fun customCallablesCanParticipateInDiscoveryWithoutOwningAFileFacade() {
        val function = object : KFunction<Any?> by Top(Facade(), "wrapped") {
            override fun call(vararg args: Any?) = "called"
        }
        val label = "opaque"
        val property = object : KProperty0<Int> by label::length {}
        val signature = typeOf<() -> String>()
        val catalog = Catalog {
            addProperty(property) { error("Unexpected property metadata") }
            addFunction(function, "sample.Route", signature, { error("Unexpected function metadata") }, true, true)
        }
        assertTrue(catalog.topLevel.isEmpty())
        val entry = catalog.functions.single()
        assertSame(function, entry.function)
        assertEquals("called", entry.function.call())
        assertEquals(listOf("sample.Route"), entry.annotations)
        assertEquals(signature, entry.signature)
        assertFalse(entry.completeFacade)
        assertNull(entry.facade)
    }

    private fun verify(expected: List<Top>, registrations: ((Top) -> Unit) -> Unit) {
        val index = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                registrations { ref ->
                    sink.addFunction(ref, "", typeOf<() -> String>(), {
                        it.addPlain(ref, 0, typeOf<String>(), null, null) { ref.name }
                    }, false, true)
                }
            }
        }))
        assertEquals(expected.size, index.all.functions.size)
        for (ref in expected) {
            assertEquals(ref.name, assertNotNull(index.resolveCallable(ref), ref.name).call())
        }
    }

    @Test fun hashingAFacadeCannotDiscardASecondDeclarationInTheSameFile() {
        val owner = Facade()
        val outer = Top(owner, "outer")
        val nested = Top(owner, "nested")
        verify(listOf(outer, nested)) { record ->
            owner.onHash = { record(nested) }
            record(outer)
        }
    }

    @Test fun comparingFacadesCannotLoseADeclarationAcrossNestedRegistrations() {
        val neighbor = Top(Facade(), "neighbor")
        val owner = Facade()
        val outer = Top(owner, "outer")
        val second = Top(owner, "second")
        val nested = List(12) { Top(Facade(), "item$it") }
        var compared = 0
        verify(listOf(outer, second, neighbor) + nested) { record ->
            record(neighbor)
            owner.onCompare = {
                // Reenter put, after the initial lookup, and force a resize with colliding keys.
                if (++compared == 2) {
                    owner.onCompare = null
                    nested.forEach(record)
                }
            }
            record(outer)
            record(second)
        }
    }

    @Test fun aThrowingFacadeCannotLeaveQueuedDeclarationsInTheCatalog() {
        val owner = Facade()
        val valid = Top(owner, "kept")
        val failure = IllegalStateException("in hashCode")
        verify(listOf(valid)) { record ->
            owner.onHash = {
                record(Top(owner, "discarded"))
                throw failure
            }
            assertSame(failure, assertFails { record(Top(owner, "failed")) })
            record(valid)
        }
    }

    @Test fun rejectedReplacementCannotChangeAPublishedBody() = rejectFacade(true)

    @Test fun rejectedFirstDeclarationCannotBeCalled() = rejectFacade(false)

    private fun rejectFacade(replace: Boolean) {
        val source = Facade()
        val valid = Top(source, "compute")
        val failure = IllegalStateException("after signature")
        var reads = 0
        val broken = object : FunctionReference(0) {
            override fun getOwner(): Facade = if (++reads == 2) throw failure else source
            override fun getSignature() = valid.signature
            override val name get() = valid.name
        }
        val index = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                fun record(ref: FunctionReference, value: String) {
                    sink.addFunction(ref, "", typeOf<() -> String>(), {
                        it.addPlain(valid, 0, typeOf<String>(), null, null) { value }
                    }, true, true)
                }
                if (replace) record(valid, "original")
                assertSame(failure, assertFails { record(broken, "rejected") })
            }
        }))
        val all = index.all
        assertEquals(2, reads)
        if (replace) {
            assertSame(valid, all.functions.single().function)
            assertEquals("original", assertNotNull(index.resolveCallable(valid)).call())
        } else {
            assertTrue(all.functions.isEmpty())
            assertNull(index.resolveCallable(valid))
            assertTrue(all.topLevel.isEmpty())
        }
    }

    @Test fun nominalGettersDoNotReplaceEachOtherOrAFunctionAcrossCatalogs() {
        val owner = Facade()
        val function = Top(owner, "getLabel")
        fun property(key: String) = object : PropertyReference0() {
            override fun getOwner() = owner
            override fun getSignature() = function.signature
            override val name get() = key
            override fun get() = key
        }
        val fields = listOf(property("label"), property("Label"))
        val entries = fields.map { field ->
            CatalogBuilder().apply {
                addProperty(field) { it.addPlain(field, 0, typeOf<String>(), null, null) { field.get() } }
            }.close(true)
        }
        for (first in listOf(true, false)) {
            val lookup = Lookup(listOf(object : ReflektIndex {
                override fun formatVersion() = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    fun registerFunction() {
                        sink.addFunction(function, "", typeOf<() -> String>(), {
                            it.addPlain(function, 0, typeOf<String>(), null, null) { "call" }
                        }, false, true)
                    }
                    if (first) registerFunction()
                    for (entry in entries) (sink as CatalogBuilder).include(entry)
                    if (!first) registerFunction()
                }
            }))
            assertEquals("call", assertNotNull(lookup.resolveCallable(function)).call())
            for (field in fields) assertEquals(field.get(), assertNotNull(lookup.resolveCallable(field)).call())
        }
    }

    @Test fun hashingAPropertyFacadePreservesBothLazyInitializers() {
        val owner = Facade()
        val property = object : PropertyReference0() {
            override fun getOwner() = owner
            override fun getSignature() = "getLabel()Ljava/lang/String;"
            override val name get() = "label"
            override fun get() = "label"
        }
        val nested = Top(owner, "nested")
        val catalog = Catalog {
            owner.onHash = {
                addFunction(nested, "", typeOf<() -> String>(), { error("eager nested") }, false, true)
            }
            addProperty(property) { error("eager getter") }
        }
        val registered = catalog.topLevel.getValue(owner)
        assertEquals(setOf(property.topLevelKey(), nested.signature), registered.keys)
        assertTrue(registered.values.none { it.isInitialized() })
    }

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

        // A null facade is discoverable, but it cannot identify an executable declaration.
        val lookup = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) = (sink as CatalogBuilder).include(file)
        }))
        lookup.all
        ref.events.clear()
        assertNull(lookup.resolveCallable(ref))
        assertEquals(listOf("owner"), ref.events)
    }
}
