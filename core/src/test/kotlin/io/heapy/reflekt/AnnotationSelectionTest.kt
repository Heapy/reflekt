package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.annotationMatches
import io.heapy.reflekt.resolution.indexedFunction
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*
import kotlin.test.*

private annotation class Mark(val source: String)
private class Marked {
    fun echo(value: Int) = value
}

class AnnotationTestIndex : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION
    override fun register(sink: IndexSink) {
        sink.addType(Marked::class, "", "", null, CLASS_FINAL, null) { builder ->
            builder.annotations(listOf(Mark("first"), Deprecated("old"), Mark("second")))
            builder.add(Marked::echo, typeOf<(Marked, Int) -> Int>(), FUNCTION_PUBLIC, listOf(Mark("function"))) {
                (it[0] as Marked).echo(it[1] as Int)
            }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.parameter("value", PARAMETER_VALUE, listOf(Mark("parameter")))
        }
    }
}

class AnnotationSelectionTest {
    @Test fun classLookupPreservesRepeatableOrderAndFiltersByExactAnnotationClass() {
        assertEquals(listOf(Mark("first"), Mark("second")), annotationMatches(Marked::class, Mark::class))
        assertEquals(listOf(Deprecated("old")), annotationMatches(Marked::class, Deprecated::class))
        assertEquals(emptyList(), annotationMatches(Marked::class, Retention::class))
        assertFailsWith<UnsupportedOperationException> { annotationMatches(Any::class, Mark::class) }
    }

    @Test fun aCustomClassCanReplaceTheIndexedOwnersAnnotations() {
        var reads = 0
        val mirror = object : KClass<Marked> by Marked::class, ClassBasedDeclarationContainer {
            override val jClass get() = Marked::class.java
            override val annotations get() = listOf(Mark("wrapper"), Deprecated("local")).also { reads++ }
        }
        assertEquals(listOf(Mark("wrapper")), annotationMatches(mirror, Mark::class))
        assertEquals(1, reads)
    }

    @Test fun rawCallableItsCanonicalHandleAndItsBoundViewUseTheSameAnnotationTable() {
        val raw = Marked::echo
        val owner = Marked()
        val bound = owner::echo
        val canonical = indexedFunction(raw)
        val view = indexedFunction(bound)
        for (fn in listOf<KCallable<*>>(raw, canonical, bound, view)) {
            assertEquals(listOf(Mark("function")), annotationMatches(fn, Mark::class))
            assertTrue(annotationMatches(fn, Deprecated::class).isEmpty())
        }
        assertEquals(2, canonical.parameters.size)
        assertTrue(annotationMatches(canonical.parameters.first(), Mark::class).isEmpty())
        for (parameter in listOf(canonical.parameters.last(), view.parameters.single())) {
            assertEquals(listOf(Mark("parameter")), annotationMatches(parameter, Mark::class))
        }
    }

    @Test fun unindexedElementsWithOwnAnnotationsUseTheirOwnTable() {
        val independent = object : KAnnotatedElement {
            override val annotations = listOf(Deprecated("old"), Mark("direct"))
        }
        assertEquals(listOf(Mark("direct")), annotationMatches(independent, Mark::class))
        val custom = object : KFunction<Int> by Marked()::echo {
            override val annotations = listOf(Mark("custom"))
        }
        assertEquals(listOf(Mark("custom")), annotationMatches(custom, Mark::class))
    }
}
