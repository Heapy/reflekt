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
            if (!fn.flags.isConstructor) continue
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
    private val selectionLock = Any()
    private fun select(): Selection = synchronized(selectionLock) {
        selection ?: Selection(metadata, ClassOperation.CONSTRUCTORS).also { selection = it }
    }

    fun primary(): Any? {
        if (!metadata.completeness.primary) return Unavailable
        val reference = metadata.primaryConstructor ?: return null
        return metadata.expose(reference)
    }

    fun all() = if (metadata.completeness.constructors) (selection ?: select()).read(metadata) else Unavailable

    fun optionalConstructor(): KCallable<*>? {
        val target = candidate(requireDefaults = true) ?: return null
        return if (metadata.requiresView(target)) metadata.expose(target.reference) else target
    }
}
