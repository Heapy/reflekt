package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.index.prepareQuery
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class CallableAnnotationSourcesTest {
    @Test fun ancestorQueriesDoNotResolveOverloadSignatures() {
        for (dispatch in listOf(0, CLASS_JVM_MEMBER_DISPATCH)) {
            val classes = HeaderClasses()
            val entry = TypeEntry(Service::class, emptyList(), emptyList(), null,
                CLASS_SIGNATURE_ANNOTATIONS or dispatch, null) { table ->
                table.signatureHeaders("echo", false, listOf(classes.child))
            }
            entry.prepareQuery(ClassOperation.SUPERTYPES)
            entry.prepareQuery(ClassOperation.ALL_SUPERCLASSES)
            assertTrue(classes.reads.isEmpty())
            entry.prepareQuery(ClassOperation.FUNCTIONS)
            assertEquals(listOf("child", "base"), classes.reads)
        }
    }

    private class Service(var text: String) {
        fun echo(input: String) = input
    }
    private annotation class Note(val value: String)

    @Test fun physicalInputAnnotationReadsResolveAnIndependentMethodFirstEvenWithoutATypeHeader() {
        for (annotated in listOf(false, true)) for (named in listOf(false, true)) {
            val events = mutableListOf<String>()
            val builder = MetadataBuilder(true)
            fun marker(name: String) = builder.deferredAnnotations(false, false) {
                events += name
                listOf(Note(name))
            }
            val flags = FUNCTION_PUBLIC or if (annotated) FUNCTION_CALL_ANNOTATIONS else 0
            builder.add(Service::echo, typeOf<(Service, String) -> String>(), flags, marker("method")) {
                (it[0] as Service).echo(it[1] as String)
            }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.parameter(if (named) "input" else null, PARAMETER_VALUE, marker("value"))
            val function = builder.build().functions.getValue(Service::echo)
            val (key, value) = function.parameters
            assertTrue(key.annotations.isEmpty())
            assertEquals(emptyList(), events)
            assertEquals(listOf(Note("value")), value.annotations)
            val order = if (annotated) listOf("method", "value") else listOf("value")
            assertEquals(order, events)
            assertSame(value.annotations, value.annotations)
            assertEquals(order, events)
            assertEquals(listOf(Note("method")), function.annotations)
            assertEquals(if (annotated) order else order + "method", events)
        }
    }

    @Test fun settersLookUpStaticMarkersOnThePropertyWithoutSubstitutingGetterOrValueAnnotations() {
        for (isStatic in listOf(false, true)) {
            val events = mutableListOf<String>()
            val builder = MetadataBuilder(true)
            fun row(name: String) = builder.deferredAnnotations(false, false) {
                events += name
                listOf(Note(name))
            }
            val property = row("property")
            val getter = row("getter")
            val writer = row("setter")
            val value = row("value")
            val bits = FUNCTION_PUBLIC or if (isStatic) FUNCTION_CALL_ANNOTATIONS else 0
            builder.add(Service::text, typeOf<(Service) -> String>(), bits, property) { (it[0] as Service).text }
            builder.getterAnnotations(getter)
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.add(Service::text, typeOf<(Service, String) -> Unit>(), bits or FUNCTION_SETTER, writer) {
                (it[0] as Service).text = it[1] as String
            }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            builder.parameter("value", PARAMETER_VALUE, value)
            val table = builder.build()
            val read = table.functions.getValue(Service::text)
            val write = table.setters.getValue(Service::text)
            assertSame(getter, read.getterAnnotations)
            assertSame(if (isStatic) property else null, write.callerAnnotations)
            assertSame(if (isStatic) property else null, read.callerAnnotations)
            assertTrue(events.isEmpty())
            assertEquals(listOf(Note("value")), write.parameters.last().annotations)
            assertEquals(listOf("value"), events)
            val owner = Service("before")
            assertEquals(Unit, write.call(owner, "after"))
            assertEquals("after", read.call(owner))
            assertEquals(listOf("value"), events)
            assertEquals(listOf(Note("setter")), write.annotations)
            assertEquals(listOf(Note("property")), read.annotations)
            assertEquals(listOf(Note("getter")), read.getterAnnotations)
            assertEquals(listOf("value", "setter", "property", "getter"), events)
        }
    }

    @Test fun overloadHeadersKeepIndependentOrderedSnapshotsAndRejectPostBuildWrites() {
        val builder = MetadataBuilder(true)
        val rows = mutableListOf<KClass<*>>(CharSequence::class, String::class)
        builder.signatureHeaders("echo", false, rows)
        rows.reverse()
        builder.signatureHeaders("echo", true, rows)
        rows.clear()
        val headers = assertNotNull(builder.build().signatureHeaders)
        assertEquals(listOf("echo", "echo"), headers.map { it.name })
        assertEquals(listOf(false, true), headers.map { it.property })
        assertEquals(listOf(CharSequence::class, String::class), headers.first().types)
        assertEquals(listOf(String::class, CharSequence::class), headers.last().types)
        assertFailsWith<IllegalStateException> { builder.signatureHeaders("after", false, emptyList()) }
    }
}
