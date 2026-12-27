package io.heapy.reflekt.selection

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.access.requiresGrant
import io.heapy.reflekt.metadata.ClassMetadata
import kotlin.reflect.KCallable
import kotlin.reflect.KParameter

internal class ConstructorResolver(val metadata: ClassMetadata) {
    private fun candidate(requireDefaults: Boolean) = metadata.functions.values.singleOrNull { fn ->
        fn.flags.isConstructor && (!requireDefaults || fn.parameters.all(KParameter::isOptional))
    }

    val single = if (metadata.completeness.constructors) {
        candidate(requireDefaults = false)?.takeUnless(metadata::requiresGrant)
    } else null

    private val selection by lazy { Selection(metadata) { it.flags.isConstructor } }

    fun primary() = if (metadata.completeness.primary) metadata.primaryConstructor?.let(metadata::expose)
        else Unavailable

    fun all() = if (metadata.completeness.constructors) selection.read(metadata) else Unavailable

    fun optionalConstructor(): KCallable<*>? {
        val target = candidate(requireDefaults = true) ?: return null
        return if (metadata.requiresGrant(target)) metadata.expose(target.reference) else target
    }
}
