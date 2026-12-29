package io.heapy.reflekt.metadata

import io.heapy.reflekt.invocation.Arguments
import kotlin.reflect.*

class Probe { fun advance(value: Int) = value + 1 }

// The generator needs a second slot for parameter flags.
class MetadataBuilder {
    fun plainParameter(name: String?) {}
    fun plainClass(type: KClass<*>) {}
    fun complete(mask: Int) {}
    fun add(
        reference: KCallable<*>, signature: KType, flags: Int, annotations: List<Annotation>?,
        invoke: (Arguments) -> Any?,
    ) {}
    fun addPlain(
        reference: KCallable<*>, flags: Int, result: KType, first: KType?, second: KType?,
        invoke: (Arguments) -> Any?,
    ) {}
    fun addAnyMethod(owner: KClass<*>, name: String, flags: Int) {}
    fun parameter(name: String?, flags: Int, annotations: List<Annotation>?) {}
}
