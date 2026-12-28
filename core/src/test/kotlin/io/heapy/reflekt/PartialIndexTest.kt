package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.annotationMatches
import io.heapy.reflekt.resolution.resolveCallable
import io.heapy.reflekt.selection.MemberResolver
import io.heapy.reflekt.types.*
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.test.*

private annotation class NoDefaults(val required: String)
private annotation class WithDefaults(val count: Int = 3)
private interface MinimalEdge
private class MinimalLeaf : MinimalEdge

class PartialIndexProvider : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION
    override fun register(sink: IndexSink) {
        sink.addType(NoDefaults::class, "", "", null, 0, null) {}
        sink.addType(WithDefaults::class, "", "", null, 0, null) {
            it.annotationDefaults { field -> if (field == "count") 3 else null }
        }
        sink.addType(MinimalEdge::class, "", "", null, 0, null) { it.supertypes(listOf(typeOf<Any>())) }
        sink.addType(MinimalLeaf::class, "", "", null, 0, null) {
            it.supertypes(listOf(typeOf<MinimalEdge>()))
        }
    }
}

private fun sameFacadeOne() = "source one"
private fun sameFacadeTwo() = "source two"

class PartialIndexTest {
    @Test fun aTypedLookupNeverEntersTheUnrelatedContextLoadersDiscoveryMonitor() {
        val unrelated = object : ClassLoader(ReflektIndex::class.java.classLoader) {}
        val thread = Thread.currentThread()
        val previous = thread.contextClassLoader
        val expected = assertNotNull(indexedEntry(MinimalLeaf::class))
        try {
            thread.contextClassLoader = unrelated
            val actual = whileMonitorHeld(Registry, 5) {
                assertSame(unrelated, Thread.currentThread().contextClassLoader)
                indexedEntry(MinimalLeaf::class)
            }
            assertSame(expected, actual)
        } finally {
            thread.contextClassLoader = previous
        }
    }

    @Test fun anIndexedAnnotationWithNoDefaultsIsDifferentFromAMissingReader() {
        assertNull(annotationDefaults(MinimalEdge::class))
        assertNull(annotationDefaults(Deprecated::class))
        assertNull(assertNotNull(annotationDefaults(NoDefaults::class))("required"))
        val reader = assertNotNull(annotationDefaults(WithDefaults::class))
        assertEquals(3, reader("count"))
        assertNull(reader("missing"))
    }

    @Test fun missingAnnotationMetadataDoesNotMeanAnIndexedClassHasNoAnnotations() {
        assertFailsWith<UnsupportedOperationException> { annotationMatches(MinimalLeaf::class, WithDefaults::class) }
    }

    @Test fun nonGenericEdgesNeedNeitherFormalParametersNorAPrecomputedClosure() {
        val leaf = assertNotNull(indexedEntry(MinimalLeaf::class)).details
        assertEquals(listOf(typeOf<MinimalEdge>(), typeOf<Any>()), leaf.allSupertypes)
        assertEquals(listOf<KClass<*>>(MinimalEdge::class, Any::class), leaf.allSuperclasses)
        val malformed = MinimalEdge::class.token(listOf(KTypeProjection.STAR), false)
        assertNull(buildMetadata { supertypes(listOf(malformed)) }.allSupertypes)
    }

    @Test fun filesWithTheSameFacadeMergeSignaturesAndLastRegistrationWinsPerSignature() {
        val evaluations = mutableListOf<String>()
        val functions = listOf(::sameFacadeOne, ::sameFacadeTwo, ::sameFacadeOne)
        val index = Lookup(listOf(object : ReflektDirectory(functions.size) {
            override fun formatVersion() = IndexFormat.VERSION
            override fun file(name: String) = -1
            override fun provider(index: Int) = object : ReflektIndex {
                override fun formatVersion() = IndexFormat.VERSION
                override fun register(sink: IndexSink) {
                    val fn = functions[index]
                    sink.addFunction(fn, "first\nsecond", typeOf<() -> String>(), { builder ->
                        evaluations.add("load$index")
                        builder.addPlain(fn, 0, typeOf<String>(), null, null) { "body$index" }
                    }, typed = true, completeFacade = true)
                }
            }
        }))
        val complete = index.all.functions.filter { it.completeFacade }
        assertEquals(functions, complete.map { it.function })
        assertEquals((functions.first() as CallableReference).owner, complete.map { it.facade }.distinct().single())
        assertEquals(listOf("first", "second"), index.all.functions.first().annotations)
        assertTrue(evaluations.isEmpty())
        fun call(fn: KFunction<*>) = assertNotNull(index.resolveCallable(fn as CallableReference)).call()
        assertEquals("body2", call(::sameFacadeOne))
        assertEquals("body1", call(::sameFacadeTwo))
        assertEquals("body2", call(::sameFacadeOne))
        assertEquals(listOf("load2", "load1"), evaluations)
    }

    @Test fun nameResolutionNeedsBothMemberGroupsAndNeverTreatsAConstructorAsAMethod() {
        fun table(mask: Int) = buildMetadata {
            addPlain(::MinimalLeaf, FUNCTION_CONSTRUCTOR, typeOf<MinimalLeaf>(), null, null) { MinimalLeaf() }
            addPlain(::sameFacadeOne, 0, typeOf<String>(), null, null) { sameFacadeOne() }
            complete(mask)
        }
        val both = COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES
        for (partial in listOf(0, COMPLETE_FUNCTIONS, COMPLETE_PROPERTIES, both or UNINDEXED_PARENT)) {
            val (public, guarded) = MemberResolver(table(partial), false).uniqueNames()
            assertTrue(public.isEmpty())
            assertNull(guarded)
        }
        val metadata = table(both)
        val resolver = MemberResolver(metadata, false)
        val (byName, guarded) = resolver.uniqueNames()
        assertNull(guarded)
        assertSame(metadata.functions.getValue(::sameFacadeOne), byName["sameFacadeOne"])
        assertNull(byName["<init>"])
        assertSame(resolver.select(ClassOperation.MEMBERS), resolver.select(ClassOperation.MEMBERS))
    }
}
