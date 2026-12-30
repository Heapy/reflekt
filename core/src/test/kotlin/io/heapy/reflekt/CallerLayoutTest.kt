package io.heapy.reflekt

import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import kotlin.reflect.*
import kotlin.test.*

class CallerLayoutTest {
    private class Target(val item: Int) {
        fun read() = item
    }

    @Test fun callerAnnotationsAloneAreReadBeforeArityValidation() {
        for (annotated in listOf(false, true)) {
            var reads = 0
            val builder = MetadataBuilder()
            val annotations = builder.deferredAnnotations(false, false) {
                reads++
                emptyList()
            }
            val flags = if (annotated) FUNCTION_CALL_ANNOTATIONS else 0
            builder.add(Target::read, typeOf<(Target) -> Int>(), flags, annotations) { (it[0] as Target).read() }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            val method = builder.build().functions.getValue(Target::read)
            assertEquals(annotated, method.hasCallerMetadata)
            assertEquals(1, method.parameterCount)
            assertTrue(method.hasInstanceReceiver)
            assertEquals(0, reads)
            assertFailsWith<IllegalArgumentException> { method.call() }
            assertEquals(if (annotated) 1 else 0, reads)
        }
    }

    private object Decoder {
        fun read(value: Int = 0) = value
        fun parse(value: Int) = value
    }

    @Test fun anOptionalJvmSlotReadsTheCallerOnceBeforeLookingUpEvenAnExplicitValue() {
        for (optional in listOf(false, true)) {
            val events = mutableListOf<String>()
            val annotations = DeferredAnnotations({ events += "caller" }) { emptyList() }
            val builder = MetadataBuilder()
            val method = if (optional) Decoder::read else Decoder::parse
            builder.add(method, typeOf<(Int) -> Int>(), FUNCTION_CALL_ANNOTATIONS, annotations) {
                events += "body"
                it[0]
            }
            builder.plainParameter("value", PARAMETER_VALUE or if (optional) PARAMETER_OPTIONAL else 0)
            val fn = builder.build().functions.getValue(method)
            val supplied = mapOf(fn.parameters.single() to 17)
            val input = object : Map<KParameter, Int> by supplied {
                override fun containsKey(key: KParameter) = supplied.containsKey(key).also { events += "has" }
                override fun get(key: KParameter) = supplied[key].also { events += "get" }
            }
            assertTrue(events.isEmpty())
            assertEquals(17, fn.callBy(input))
            val order = if (optional) listOf("caller", "has", "get") else listOf("has", "get", "caller")
            assertEquals(order + "body", events)
        }
    }

    @Test fun bindingAPropertyCanExposeAnOtherwiseHiddenCaller() {
        for (named in listOf(false, true)) {
            val builder = MetadataBuilder()
            val signature = typeOf<(Target) -> Int>()
            builder.add(Target::item, signature, FUNCTION_PUBLIC, emptyList()) { (it[0] as Target).item }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            val source = builder.build().functions.getValue(Target::item)
            var reads = 0
            val observed = object : KType by signature {
                override val arguments get() = signature.arguments.also { reads++ }
            }
            val descriptor = object : DescriptorVariables(emptyList(), observed, boundOnly = true) {
                override fun expose(token: KType) = token
            }
            val method = GeneratedFunction(source.reference, signature, source.bits, source.metadata,
                descriptor, source.body, source.slots, null, null)
            val target = Target(42)
            assertEquals(42, method.call(target))
            val bound = BoundFunction(method, target)
            assertEquals(0, reads)
            assertEquals(42, if (named) bound.callBy(emptyMap()) else bound.call())
            assertEquals(1, reads)
        }
    }
}
