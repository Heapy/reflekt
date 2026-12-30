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
