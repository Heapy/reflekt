package io.heapy.reflekt

import io.heapy.reflekt.access.*
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.MutablePropertyReference2Impl
import kotlin.reflect.typeOf
import kotlin.test.*

class BoundPropertyAnnotationsTest {
    private annotation class Note(val value: String)

    private class Owner {
        @Note("property") var value: String = "fresh"
        var String.extension: String
            get() = this + value
            set(text) { value = this + text }
        fun peer(a: Int, b: Int) = a + b
    }

    @Test fun extensionAndValueShareASetterTableButOnlyBoundReadsScanTheClass() {
        val property = MutablePropertyReference2Impl(
            Owner::class.java, "extension", "getExtension(Ljava/lang/String;)Ljava/lang/String;", 0,
        )
        val events = mutableListOf<String>()
        val table = MetadataBuilder().run {
            fun row(label: String) = deferredAnnotations(false, false) {
                events += label
                listOf(Note(label))
            }
            add(Owner::peer, typeOf<(Owner, Int, Int) -> Int>(), FUNCTION_PUBLIC, row("peer")) { 0 }
            plainParameter(null, PARAMETER_INSTANCE)
            plainParameter("a", PARAMETER_VALUE)
            plainParameter("b", PARAMETER_VALUE)
            add(property, typeOf<(Owner, String) -> String>(), FUNCTION_EXTENSION, emptyList()) { "fresh" }
            plainParameter(null, PARAMETER_INSTANCE)
            parameter(null, PARAMETER_EXTENSION, row("reader"))
            add(property, typeOf<(Owner, String, String) -> Unit>(), FUNCTION_EXTENSION or FUNCTION_SETTER,
                emptyList()) { Unit }
            plainParameter(null, PARAMETER_INSTANCE)
            parameter(null, PARAMETER_EXTENSION, row("writer"))
            parameter("value", PARAMETER_VALUE, row("value"))
            build()
        }
        val getter = readMember(property, table.functions.getValue(property))
        val setter = table.setters.getValue(property)
        val bound = BoundFunction(setter, Owner())
        assertTrue(events.isEmpty())
        assertEquals(Note("reader"), getter.parameters.last().annotations.single())
        assertEquals(listOf("reader"), events)
        assertEquals(Note("value"), setter.parameters.last().annotations.single())
        assertEquals(listOf("reader", "writer", "value"), events)
        assertEquals(Note("writer"), bound.parameters.first().annotations.single())
        assertEquals(Note("value"), bound.parameters.last().annotations.single())
        assertEquals(listOf("reader", "writer", "value", "peer"), events)
    }

    private fun declarations(events: MutableList<String>, failure: Throwable? = null) = MetadataBuilder().run {
        fun row(label: String) = deferredAnnotations(false, label == "constructor") {
            events += label
            if (label == "a" && failure != null) throw failure
            listOf(Note(label))
        }
        add(::Owner, typeOf<() -> Owner>(), FUNCTION_CONSTRUCTOR, row("constructor")) { Owner() }
        add(Owner::peer, typeOf<(Owner, Int, Int) -> Int>(), FUNCTION_PUBLIC, row("peer")) {
            (it[0] as Owner).peer(it[1] as Int, it[2] as Int)
        }
        plainParameter(null, PARAMETER_INSTANCE)
        parameter("a", PARAMETER_VALUE, row("a"))
        parameter("b", PARAMETER_VALUE, row("b"))
        add(Owner::value, typeOf<(Owner) -> String>(), FUNCTION_PUBLIC, row("property")) { (it[0] as Owner).value }
        getterAnnotations(row("getter"))
        plainParameter(null, PARAMETER_INSTANCE)
        add(Owner::value, typeOf<(Owner, String) -> Unit>(), FUNCTION_SETTER or FUNCTION_SETTER_METHOD, row("setter")) {
            (it[0] as Owner).value = it[1] as String
        }
        plainParameter(null, PARAMETER_INSTANCE)
        parameter("value", PARAMETER_VALUE, row("input"))
        build()
    }

    @Test fun eachBoundReadScansThePhysicalOwnerAndKeepsItsOwnResult() {
        val expected = Owner::class.java.declaredMethods.flatMap {
            when (it.name) {
                "getValue\$annotations" -> listOf("property")
                "getValue" -> listOf("getter")
                "setValue" -> listOf("setter", "input")
                "peer" -> listOf("peer", "a", "b")
                else -> emptyList()
            }
        } + "constructor"
        assertEquals(8, expected.size)
        for (start in listOf("property", "getter", "setter", "input")) {
            val events = mutableListOf<String>()
            val table = declarations(events)
            val owner = Owner()
            val property = owner::value
            fun bound(fn: GeneratedFunction) = BoundFunction(fn, owner, null, owner, null, property as CallableReference)
            val reader = bound(table.functions.getValue(Owner::value))
            val writer = bound(table.setters.getValue(Owner::value))
            val getter = readMember(property, reader)
            val setter = writeMember(property, writer)
            val key = setter.parameters.single()
            assertTrue(getter.parameters.isEmpty())
            setter.callBy(mapOf(key to "next"))
            assertEquals("next", getter.call())
            assertTrue(events.isEmpty())
            val reads = mapOf("property" to reader, "getter" to getter, "setter" to setter, "input" to key)
            assertEquals(Note(start), reads.getValue(start).annotations.single())
            assertEquals(expected, events)
            for ((label, element) in reads) assertEquals(Note(label), element.annotations.single())
            assertEquals(expected, events)
        }
    }

    @Test fun failedBoundReadsLeaveIndependentUnboundAndMethodViewsUsable() {
        val events = mutableListOf<String>()
        val failure = ExceptionInInitializerError("failing peer")
        val table = declarations(events, failure)
        val owner = Owner()
        val property = owner::value
        val declaration = table.functions.getValue(Owner::value)
        val unbound = readMember(Owner::value, declaration)
        assertEquals(Note("getter"), unbound.annotations.single())
        assertEquals(listOf("getter"), events)
        val bound = BoundFunction(declaration, owner, null, owner, null, property as CallableReference)
        val peer = BoundFunction(table.functions.getValue(Owner::peer), owner)
        assertEquals(Note("peer"), peer.annotations.single())
        assertSame(failure, assertFails { bound.annotations })
        assertSame(failure, assertFails { readMember(property, bound).annotations })
        assertEquals(1, events.count { it == "a" })
        assertFalse("constructor" in events)
        assertEquals(Note("property"), declaration.annotations.single())
        assertEquals(Note("getter"), unbound.annotations.single())
        assertEquals("fresh", bound.call())
        assertEquals(7, peer.call(3, 4))
    }
}
