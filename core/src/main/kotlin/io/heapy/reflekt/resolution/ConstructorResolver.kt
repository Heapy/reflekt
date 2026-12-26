package io.heapy.reflekt.resolution

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.access.requiresGrant
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.reflect.KClass
import kotlin.reflect.KParameter

internal class ConstructorResolver(val metadata: ClassMetadata) {
    val single = if (metadata.completeness.constructors)
        metadata.functions.values.singleOrNull { it.flags.isConstructor }?.takeUnless(metadata::requiresGrant)
    else null

    private val selection by lazy { Selection.from(metadata) { it.flags.isConstructor } }

    fun primary() = if (metadata.completeness.primary) metadata.primaryConstructor?.let(metadata::expose)
        else Unavailable

    fun all() = if (metadata.completeness.constructors) selection.read(metadata) else Unavailable

    fun create(type: KClass<*>): Any? {
        if (!metadata.completeness.constructors) return Unavailable
        val target = metadata.functions.values.singleOrNull { fn ->
            fn.flags.isConstructor && fn.parameters.all(KParameter::isOptional)
        } ?: throw IllegalArgumentException("Expected one constructor with no required parameters for $type")
        val callable = if (metadata.requiresGrant(target)) metadata.expose(target.reference) else target
        return callable.callBy(emptyMap())
    }
}
