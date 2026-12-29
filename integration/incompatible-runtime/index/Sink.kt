package io.heapy.reflekt.index

import io.heapy.reflekt.metadata.MetadataBuilder
import kotlin.reflect.*

class Probe

// Same JVM descriptor as the real sink. Its constructor callback accepts the wrong input.
interface IndexSink {
    fun addType(
        type: KClass<*>, annotations: String, ancestors: String, instance: (() -> Any)?,
        modifiers: Int, constructors: ((String) -> Unit)?, details: (MetadataBuilder) -> Unit,
    )
    fun addProperty(property: KProperty<*>, details: (MetadataBuilder) -> Unit)
    fun addFunction(
        function: KFunction<*>, annotations: String, signature: KType, details: (MetadataBuilder) -> Unit,
        typed: Boolean, completeFacade: Boolean,
    )
}
