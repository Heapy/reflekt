package io.heapy.reflekt.metadata

import io.heapy.reflekt.ParameterModifiers
import kotlin.reflect.*

internal class ParameterMetadata(
    override val index: Int, override val name: String?, override val type: KType,
    private val modifiers: ParameterModifiers,
    private val metadata: List<Annotation>?, private val reference: KCallable<*>,
) : KParameter {
    override val kind get() = modifiers.kind
    override val isOptional get() = modifiers.isOptional
    val overrideDefault get() = modifiers.overrideDefault
    override val isVararg get() = modifiers.isVararg
    override val annotations get() = metadata ?: reference.parameters[index].annotations
    override fun toString() = name ?: kind.name
}
