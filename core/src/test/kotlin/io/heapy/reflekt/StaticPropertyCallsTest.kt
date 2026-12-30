package io.heapy.reflekt

import io.heapy.reflekt.access.readMember
import io.heapy.reflekt.access.writeMember
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.typeOf
import kotlin.test.*

class StaticPropertyCallsTest {
    private annotation class Marker(val name: String)
    private object Settings {
        @JvmStatic var label = "initial"
        fun peer() = 0
    }

    private fun properties(
        events: MutableList<String>, grouped: Boolean, failure: Throwable? = null,
    ) = MetadataBuilder().run {
        fun row(name: String) = deferredAnnotations(grouped, false) {
            events += name
            if (name == "peer" && failure != null) throw failure
            listOf(Marker(name))
        }
        val dispatch = PARAMETER_INSTANCE or PARAMETER_OBJECT_RECEIVER
        val flags = FUNCTION_PUBLIC or FUNCTION_CALL_ANNOTATIONS
        add(Settings::peer, typeOf<(Settings) -> Int>(), FUNCTION_PUBLIC, row("peer")) { 0 }
        plainParameter(null, PARAMETER_INSTANCE)
        add(Settings::label, typeOf<(Settings) -> String>(), flags, row("property")) {
            events += "get"
            Settings.label
        }
        plainParameter(null, dispatch)
        add(Settings::label, typeOf<(Settings, String) -> Unit>(),
            flags or FUNCTION_SETTER or FUNCTION_SETTER_METHOD, emptyList()) {
            events += "set"
            Settings.label = it[1] as String
        }
        plainParameter(null, dispatch)
        plainParameter("value", PARAMETER_VALUE)
        build()
    }

    @Test fun aStaticPropertyKeepsItsMarkerSeparateFromTheAnnotatedGetterSetterAndInput() {
        val events = mutableListOf<String>()
        val table = MetadataBuilder().run {
            fun row(name: String) = deferredAnnotations(false, false) {
                events += name
                listOf(Marker(name))
            }
            val dispatch = PARAMETER_INSTANCE or PARAMETER_OBJECT_RECEIVER
            val flags = FUNCTION_PUBLIC or FUNCTION_CALL_ANNOTATIONS
            add(Settings::label, typeOf<(Settings) -> String>(), flags, row("property")) { Settings.label }
            getterAnnotations(row("getter"))
            plainParameter(null, dispatch)
            add(Settings::label, typeOf<(Settings, String) -> Unit>(),
                flags or FUNCTION_SETTER or FUNCTION_SETTER_METHOD, row("setter")) {
                Settings.label = it[1] as String
            }
            plainParameter(null, dispatch)
            parameter("value", PARAMETER_VALUE, row("value"))
            build()
        }
        val read = table.functions.getValue(Settings::label)
        val write = table.setters.getValue(Settings::label)
        val getter = readMember(Settings::label, read)
        val setter = writeMember(Settings::label, write)
        assertTrue(setter.parameters.first().annotations.isEmpty())
        assertTrue(events.isEmpty())
        assertEquals(Marker("value"), setter.parameters.last().annotations.single())
        assertEquals(listOf("value"), events)
        assertEquals(Marker("setter"), setter.annotations.single())
        assertEquals(Marker("getter"), getter.annotations.single())
        assertEquals(listOf("value", "setter", "getter"), events)
        assertEquals(Unit, BoundFunction(write, Settings).call("bound"))
        assertEquals(listOf("value", "setter", "getter", "property"), events)
        assertEquals(Marker("property"), read.annotations.single())
        assertEquals("bound", getter.call(Settings))
        assertEquals(4, events.size)
    }

    @Test fun eitherStaticAccessorCanBeFirstToResolveThePropertyMarker() {
        for (grouped in listOf(false, true)) for (bound in listOf(false, true))
            for (write in listOf(false, true)) for (named in listOf(false, true)) {
                Settings.label = "before"
                val events = mutableListOf<String>()
                val table = properties(events, grouped)
                val target = (if (write) table.setters else table.functions).getValue(Settings::label)
                val view = if (bound) BoundFunction(target, Settings) else target
                val values = buildList {
                    if (!bound) add(Settings)
                    if (write) add("next")
                }
                if (write) {
                    assertTrue(view.annotations.isEmpty())
                    assertTrue(view.parameters.last().annotations.isEmpty())
                    assertFailsWith<IllegalArgumentException> { view.callBy(emptyMap()) }
                }
                assertTrue(events.isEmpty())
                val result = if (named) view.callBy(view.parameters.zip(values).toMap())
                    else view.call(*values.toTypedArray())
                if (write) {
                    assertEquals(Unit, result)
                    assertEquals("next", Settings.label)
                } else assertEquals("before", result)
                assertEquals(if (write) "set" else "get", events.last())
                val scan = if (bound || grouped) listOf("peer", "property") else emptyList()
                assertEquals(scan, events.dropLast(1).sorted())
                if (write) assertTrue(view.annotations.isEmpty())
            }
    }

    @Test fun aBoundSetterPreservesTheMarkerFailureAcrossArityAndNamedCalls() {
        val events = mutableListOf<String>()
        val failure = ExceptionInInitializerError("sibling")
        val table = properties(events, grouped = false, failure)
        val setter = table.setters.getValue(Settings::label)
        val bound = BoundFunction(setter, Settings)
        assertSame(failure, assertFails { bound.call() })
        assertSame(failure, assertFails { bound.callBy(mapOf(bound.parameters.single() to "never")) })
        assertTrue(bound.annotations.isEmpty())
        assertEquals(1, events.count { it == "peer" })
        assertFalse("set" in events)
        assertEquals(Unit, setter.call(Settings, "live"))
        assertEquals("live", Settings.label)
    }
}
