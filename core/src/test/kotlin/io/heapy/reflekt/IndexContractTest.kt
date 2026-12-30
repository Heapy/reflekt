package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.ProtectedEnumMethod
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import java.util.function.BooleanSupplier
import kotlin.reflect.KClass
import kotlin.reflect.typeOf
import kotlin.test.*

class IndexContractTest {
    private enum class Item { FIRST }
    private class First
    private class Second

    private fun provider(
        version: () -> Int = { IndexFormat.VERSION }, register: (IndexSink) -> Unit,
    ) = object : ReflektIndex {
        override fun formatVersion() = version()
        override fun register(sink: IndexSink) = register(sink)
    }

    private fun file(position: (String) -> Int, register: (IndexSink) -> Unit) = object : ReflektDirectory(1) {
        override fun formatVersion() = IndexFormat.VERSION
        override fun file(name: String) = position(name)
        override fun provider(index: Int) = provider(register = register)
    }

    @Test fun directDirectoryRegistrationValidatesAndRegistersExactlyOnceInServiceOrder() {
        val types = listOf(Second::class, First::class)
        val calls = mutableListOf<String>()
        val directory = object : ReflektDirectory(types.size) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String) = error("Mixed contributors must use complete discovery")
            override fun provider(index: Int) = provider({
                calls += "check $index"
                IndexFormat.VERSION
            }) {
                calls += "register $index"
                it.addType(types[index], "", "", null, 0, null) {}
            }
        }
        val index = Lookup(listOf(directory, provider { calls += "plain" }))
        assertEquals(First::class, index.find(First::class.qualifiedName!!))
        assertEquals(types, index.all.types.keys.toList())
        assertEquals(listOf("check 0", "register 0", "check 1", "register 1", "plain"), calls)
    }

    @Test fun missingVersionMethodReportsTheProviderAndOtherLinkageErrorsPropagate() {
        val legacy = provider({ throw AbstractMethodError("formatVersion") }) { fail("Unexpected registration") }
        val message = assertFailsWith<IllegalArgumentException> { Lookup(listOf(legacy)) }.message.orEmpty()
        assertContains(message, legacy.javaClass.name)
        assertContains(message, "Expected ${IndexFormat.VERSION}, found unversioned")
        val problem = NoSuchMethodError("dependency failure")
        val broken = provider({ throw problem }) { fail("Unexpected registration") }
        assertSame(problem, assertFailsWith<NoSuchMethodError> { Lookup(listOf(broken)) })
    }

    @Test fun optionalClassAbsenceIsDistinctFromFormatAndInitializationFailure() {
        val missing = NoClassDefFoundError("optional/Api").apply { initCause(ClassNotFoundException("optional.Api")) }
        unavailableDeclaration(missing, "consumer")
        val broken = NoClassDefFoundError("consumer").apply { initCause(ExceptionInInitializerError("failed")) }
        for (error in listOf(broken, NoClassDefFoundError("no diagnostic"))) {
            assertSame(error, assertFailsWith<NoClassDefFoundError> { unavailableDeclaration(error, "consumer") })
        }
    }

    @Test fun inheritedEnumBridgesRetainTheOwnerAndTheProtectedJvmSignatures() {
        val metadata = buildMetadata {
            registerInherited(this, "toString", typeOf<(Item) -> String>(), FUNCTION_PUBLIC)
            plainParameter(null, PARAMETER_INSTANCE)
            registerInherited(this, "clone", typeOf<(Item) -> Any>(), FUNCTION_PROTECTED)
            plainParameter(null, PARAMETER_INSTANCE)
            registerInherited(this, "finalize", typeOf<(Item) -> Unit>(), FUNCTION_PROTECTED)
            plainParameter(null, PARAMETER_INSTANCE)
        }
        val functions = metadata.functions.values.associateBy { it.name }
        assertEquals("FIRST", functions.getValue("toString").call(Item.FIRST))
        for (signature in listOf("clone()Ljava/lang/Object;", "finalize()V")) {
            val method = functions.getValue(signature.substringBefore('('))
            val reference = assertIs<ProtectedEnumMethod>(method.reference)
            assertSame(Item::class.java, reference.declaringClass)
            assertEquals(signature, reference.signature)
            assertEquals(Item::class, method.parameters.single().type.classifier)
            assertFailsWith<NullPointerException> { method.body(arrayOf(null)) }
            assertFailsWith<UnsupportedOperationException> { method.body(arrayOf(Item.FIRST)) }
        }
    }

    class EnumPolicy : BooleanSupplier {
        override fun getAsBoolean() = ProtectedEnumMethod.hideFinalizer
    }

    @Test fun changingTheJavaVersionPropertyCannotChangeThePlatformMemberSet() {
        val probe = EnumPolicy::class.java
        val loader = ScopeClasses(javaClass.classLoader, probe.name, ProtectedEnumMethod::class.java.name)
        val policy = loader.loadClass(probe.name).getDeclaredConstructor().newInstance() as BooleanSupplier
        val property = "java.specification.version"
        val modern = Runtime.version().feature() >= 18
        val previous = System.setProperty(property, if (modern) "17" else "25")
        try {
            assertEquals(modern, policy.asBoolean)
        } finally {
            if (previous == null) System.clearProperty(property) else System.setProperty(property, previous)
        }
    }

    @Test fun enumMemberLookupUsesTheRunningJdkAndLeavesProtectedAccessIntact() {
        val entry = TypeEntry(Item::class, emptyList(), emptyList(), null, CLASS_ENUM, null) { table ->
            registerInherited(table, "clone", typeOf<(Item) -> Any>(), FUNCTION_PROTECTED)
            table.plainParameter(null, PARAMETER_INSTANCE)
            registerInherited(table, "finalize", typeOf<(Item) -> Unit>(), FUNCTION_PROTECTED)
            table.plainParameter(null, PARAMETER_INSTANCE)
        }
        val functions = entry.details.functions.values
        val clone = functions.single { it.name == "clone" }
        assertEquals(kotlin.reflect.KVisibility.PROTECTED, clone.visibility)
        assertTrue(clone.requiresAccess(false))
        val finalize = functions.singleOrNull { it.name == "finalize" }
        val method = Enum::class.java.declaredMethods.singleOrNull { it.name == "finalize" }
        if (method == null || method.isAnnotationPresent(java.lang.Deprecated::class.java)) {
            assertNull(finalize)
            assertEquals(1, functions.size)
        } else {
            assertNotNull(finalize)
            assertNull(finalize.visibility)
            assertTrue(finalize.requiresAccess(false))
        }
    }

    @Test fun warmNamesAndCompleteDiscoveryDoNotRevisitTheDirectorySwitch() {
        var scans = 0
        var registrations = 0
        val first = First::class.qualifiedName!!
        val second = Second::class.qualifiedName!!
        val index = Lookup(listOf(file({
            scans++
            if (it == first || it == second) 0 else -1
        }) {
            registrations++
            it.addType(First::class, "", "", null, 0, null) {}
            it.addType(Second::class, "", "", null, 0, null) {}
        }))
        class Local
        assertNull(index.entry(Local::class))
        assertEquals(0, scans)
        assertEquals(First::class, index.find(first))
        val entry = assertNotNull(index.entry(First::class))
        assertEquals(First::class, index.find(first))
        assertEquals(1, scans)
        assertSame(entry, index.all.types.getValue(First::class))
        assertEquals(Second::class, index.find(second))
        assertSame(index.all.types.getValue(Second::class), index.entry(Second::class))
        assertNull(index.find("absent"))
        assertNull(index.entry(String::class))
        assertEquals(1, registrations)
        assertEquals(1, scans)
    }

    @Test fun publicationDuringFileSelectionDoesNotStartAnotherContribution() {
        lateinit var index: Lookup
        var nested: TypeEntry? = null
        var calls = 0
        var scans = 0
        val name = First::class.qualifiedName!!
        index = Lookup(listOf(file({
            if (++scans == 1) nested = index.entry(First::class)
            0
        }) {
            calls++
            it.addType(First::class, "", "", null, 0, null) {}
        }))
        assertEquals(First::class, index.find(name))
        assertSame(assertNotNull(nested), index.all.types.getValue(First::class))
        assertEquals(2, scans)
        assertEquals(1, calls)
    }

    @Test fun aNameQueryCanCompleteDiscoveryBeforeOpeningItsFile() {
        lateinit var index: Lookup
        val name = Second::class.qualifiedName!!
        var calls = 0
        index = Lookup(listOf(file({
            index.all
            0
        }) {
            calls++
            it.addType(Second::class, "", "", null, 0, null) {}
        }))
        assertEquals(Second::class, index.find(name))
        assertEquals(Second::class, index.all.names.getValue(name))
        assertEquals(1, calls)
    }

    @Test fun publicationDuringSelectionDoesNotReplayClassAccessors() {
        val key = First::class.qualifiedName!!
        for (typed in listOf(false, true)) {
            var reads = 0
            var comparisons = 0
            val wrapped = object : KClass<First> by First::class {
                override fun equals(other: Any?): Boolean {
                    comparisons++
                    return other === this
                }
                override fun hashCode() = System.identityHashCode(this)
                override val qualifiedName: String get() {
                    reads++
                    return key
                }
            }
            lateinit var index: Lookup
            var scans = 0
            var publishedReads = -1
            index = Lookup(listOf(file({
                if (++scans == 1) {
                    assertSame<KClass<*>?>(wrapped, index.entry(wrapped)?.type)
                    assertTrue(comparisons <= 1, "The same class was compared twice within one file lookup")
                    publishedReads = reads
                }
                0
            }) { it.addType(wrapped, "", "", null, 0, null) {} }))
            val selected = if (typed) index.entry(wrapped)?.type else index.find(key)
            assertSame<KClass<*>?>(wrapped, selected)
            assertEquals(2, scans)
            assertTrue(publishedReads > 0)
            assertEquals(publishedReads, reads)
        }
    }

    @Test fun closedAggregateCannotImportAnotherPublishedFile() {
        val saved = CatalogBuilder()
        saved.addType(Second::class, "", "", null, 0, null) {}
        val single = saved.close(true)
        lateinit var retained: CatalogBuilder
        val catalog = Catalog {
            retained = this
            addType(First::class, "", "", null, 0, null) {}
        }
        retained.include(single)
        assertNull(retained.find(Second::class.qualifiedName!!))
        assertEquals(setOf<KClass<*>>(First::class), catalog.types.keys)
    }
}
