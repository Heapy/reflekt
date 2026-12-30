package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.KParameter
import kotlin.reflect.typeOf
import kotlin.test.*

private fun entryPoint(value: String = "default") = value
@JvmInline private value class CallCode(val value: Int)
private fun byCode(name: String, code: CallCode? = null) = name + (code?.value ?: 0)
private fun withCount(name: String, code: CallCode? = null, count: Int = 2) = byCode(name, code) + count

class StaticCallAnnotationsTest {
    private annotation class Marker(val name: String)

    private fun valueDefaults(events: MutableList<String>, mixed: Boolean) = MetadataBuilder().run {
        val reference = if (mixed) ::withCount else ::byCode
        val signature = if (mixed) typeOf<(String, CallCode?, Int) -> String>()
            else typeOf<(String, CallCode?) -> String>()
        val lookup = deferredAnnotations(false, false) {
            events += "method"
            listOf(Marker("method"))
        }
        add(reference, signature, FUNCTION_STATIC or FUNCTION_CALL_ANNOTATIONS, lookup) {
            events += "body"
            val name = it[0] as String
            val code = if (isOmitted(it[1])) null else it[1] as CallCode?
            if (mixed) withCount(name, code, if (isOmitted(it[2])) 2 else it[2] as Int)
            else byCode(name, code)
        }
        plainParameter("name", PARAMETER_VALUE)
        plainParameter("code", PARAMETER_VALUE or PARAMETER_OPTIONAL or PARAMETER_INLINE_DEFAULT)
        if (mixed) plainParameter("count", PARAMETER_VALUE or PARAMETER_OPTIONAL)
        build().functions.getValue(reference)
    }

    @Test fun onlyOrdinaryDefaultsRequireEarlyStaticLookup() {
        for (mixed in listOf(false, true)) {
            val events = mutableListOf<String>()
            val missing = valueDefaults(events, mixed)
            assertFailsWith<IllegalArgumentException> { missing.callBy(emptyMap()) }
            assertEquals(if (mixed) listOf("method") else emptyList(), events)
            events.clear()
            val method = valueDefaults(events, mixed)
            val args = object : Map<KParameter, Any?> by emptyMap() {
                override fun containsKey(key: KParameter): Boolean {
                    events += key.name!!
                    return key.index == 0
                }
                override fun get(key: KParameter) = "value"
            }
            assertEquals(if (mixed) "value02" else "value0", method.callBy(args))
            assertEquals(if (mixed) listOf("method", "name", "code", "count", "body")
                else listOf("name", "code", "method", "body"), events)
            val keys = method.parameters
            assertEquals(if (mixed) "other42" else "other4",
                method.callBy(mapOf(keys[0] to "other", keys[1] to CallCode(4))))
            assertEquals(1, events.count { it == "method" })
        }
    }

    private fun entry(
        events: MutableList<String>, optional: Boolean, lookup: Boolean = true,
        grouped: Boolean = false, annotated: Boolean = false, failure: Throwable? = null,
    ): GeneratedFunction {
        val builder = MetadataBuilder()
        val flags = FUNCTION_STATIC or if (lookup) FUNCTION_CALL_ANNOTATIONS else 0
        val annotations = builder.deferredAnnotations(grouped, false) {
            events += "method"
            if (failure != null) throw failure
            listOf(Marker("method"))
        }
        builder.add(::entryPoint, typeOf<(String) -> String>(), flags, annotations) {
            events += "body"
            if (isOmitted(it[0])) entryPoint() else entryPoint(it[0] as String)
        }
        val parameter = if (annotated) builder.deferredAnnotations(grouped, false) {
            events += "parameter"
            listOf(Marker("parameter"))
        } else emptyList()
        builder.parameter("value", PARAMETER_VALUE or if (optional) PARAMETER_OPTIONAL else 0, parameter)
        return builder.build().functions.getValue(::entryPoint)
    }

    private class Inputs(
        private val events: MutableList<String>, private val present: Boolean,
    ) : Map<KParameter, Any?> by emptyMap() {
        override fun containsKey(key: KParameter): Boolean {
            events += "contains"
            return present
        }
        override fun get(key: KParameter): String {
            events += "get"
            return "explicit"
        }
    }

    @Test fun lookupPrecedesArityAndCanFailWithoutEnteringTheBody() {
        for (optional in listOf(false, true)) {
            val events = mutableListOf<String>()
            val failure = ExceptionInInitializerError("static method")
            val method = entry(events, optional, failure = failure)
            assertEquals(optional, method.parameters.single().isOptional)
            assertTrue(events.isEmpty())
            assertSame(failure, assertFails { method.call() })
            assertEquals(listOf("method"), events)
            events.clear()
            assertSame(failure, assertFails { method.callBy(Inputs(events, true)) })
            assertEquals(if (optional) listOf("method") else listOf("contains", "get", "method"), events)
        }
    }

    @Test fun staticCallersPreserveTheOrderOfUserMapReadsAndArgumentPreparation() {
        for (optional in listOf(false, true)) for (present in listOf(false, true)) {
            val events = mutableListOf<String>()
            val method = entry(events, optional)
            val arguments = Inputs(events, present)
            when {
                present -> assertEquals("explicit", method.callBy(arguments))
                optional -> assertEquals("default", method.callBy(arguments))
                else -> assertFailsWith<IllegalArgumentException> { method.callBy(arguments) }
            }
            val expected = buildList {
                if (optional) add("method")
                add("contains")
                if (present) add("get")
                if (present && !optional) add("method")
                if (present || optional) add("body")
            }
            assertEquals(expected, events)
            events.clear()
            assertEquals("positional", method.call("positional"))
            assertEquals(if (optional || present) listOf("body") else listOf("method", "body"), events)
        }
    }

    @Test fun aPackageDefaultCanBindWithoutLookingUpTheMethod() {
        val events = mutableListOf<String>()
        val method = entry(events, optional = true, lookup = false)
        assertEquals("default", method.callBy(emptyMap()))
        assertEquals("actual", method.call("actual"))
        assertTrue(method.parameters.single().annotations.isEmpty())
        assertEquals(listOf("body", "body"), events)
        assertEquals(Marker("method"), method.annotations.single())
        assertEquals(listOf("body", "body", "method"), events)
    }

    @Test fun aJvmParameterTableResolvesTheStaticMethodEvenForASingleBareArgument() {
        for (grouped in listOf(false, true)) for (annotated in listOf(false, true)) {
            val events = mutableListOf<String>()
            val method = entry(events, optional = false, grouped = grouped, annotated = annotated)
            val key = method.parameters.single()
            assertTrue(events.isEmpty())
            if (annotated) assertEquals(Marker("parameter"), key.annotations.single())
            else assertTrue(key.annotations.isEmpty())
            val reads = when {
                annotated -> listOf("method", "parameter")
                grouped -> emptyList()
                else -> listOf("method")
            }
            assertEquals(reads, events)
            assertEquals("named", method.callBy(mapOf(key to "named")))
            assertEquals(reads.ifEmpty { listOf("method") } + "body", events)
        }
    }
}
