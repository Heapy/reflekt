package io.heapy.reflekt.model

import kotlin.reflect.*

internal open class ParameterMetadata(
    override val index: Int, override val name: String?, override val type: KType,
    private val modifiers: ParameterModifiers,
    private val metadata: List<Annotation>?, private val reference: KCallable<*>,
) : KParameter {
    override val kind get() = modifiers.kind
    override val isOptional get() = modifiers.isOptional
    val overrideDefault get() = modifiers.overrideDefault
    val objectReceiver get() = modifiers.objectReceiver
    val anyErasure get() = modifiers.anyErasure
    override val isVararg get() = modifiers.isVararg
    override val annotations get() = metadata ?: reference.parameters[index].annotations
    override fun toString() = name ?: kind.name
}

/** Reflection can advertise a substituted type while the actual JVM declaration accepts a wider one. */
internal class ErasedParameter(
    index: Int, name: String?, type: KType, modifiers: ParameterModifiers,
    annotations: List<Annotation>?, reference: KCallable<*>,
    val direct: KClass<*>?, val defaults: KClass<*>?,
) : ParameterMetadata(index, name, type, modifiers, annotations, reference)

/** Whether an explicit override inherited this parameter's default from a base declaration. */
public fun KParameter.hasOverrideDefault(): Boolean = this is ParameterMetadata && overrideDefault
