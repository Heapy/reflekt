package io.heapy.reflekt.selection

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.access.requiresView
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.model.ClassOperation
import kotlin.reflect.KCallable
import kotlin.reflect.KParameter

internal class ConstructorResolver(@JvmField val metadata: ClassMetadata) {
    private fun candidate(requireDefaults: Boolean): GeneratedFunction? {
        var result: GeneratedFunction? = null
        for (fn in metadata.functions.values) {
            if (!fn.isConstructor) continue
            if (requireDefaults && !fn.parameters.all(KParameter::isOptional)) continue
            if (result != null) return null
            result = fn
        }
        return result
    }

    @JvmField val single = if (metadata.completeness.constructors) {
        val target = candidate(requireDefaults = false)
        if (target != null && !metadata.requiresView(target)) target else null
    } else null

    @Volatile private var selection: Selection? = null

    // Building a plan can run a callable's hashCode. Lock only to retain the first completed plan.
    @Synchronized private fun publish(candidate: Selection): Selection =
        selection ?: candidate.also { selection = it }

    fun primary(): Any? {
        if (!metadata.completeness.primary) return Unavailable
        val reference = metadata.primaryConstructor ?: return null
        return metadata.expose(reference)
    }

    fun all(): Any {
        if (!metadata.completeness.constructors) return Unavailable
        val plan = selection ?: publish(Selection(metadata, ClassOperation.CONSTRUCTORS))
        return plan.read(metadata)
    }

    fun optionalConstructor(): KCallable<*>? {
        val target = candidate(requireDefaults = true) ?: return null
        return if (metadata.requiresView(target)) metadata.expose(target.reference) else target
    }
}
