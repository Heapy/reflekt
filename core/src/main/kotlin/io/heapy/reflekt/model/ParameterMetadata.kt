package io.heapy.reflekt.model

import kotlin.jvm.internal.ClassReference
import kotlin.reflect.*

// The JVM factory can supply Full type tokens even when no fallback adapter is installed.
@JvmField internal val fullReferences = Any::class !is ClassReference

internal open class ParameterMetadata(
    override val index: Int, override val name: String?, @JvmField val token: KType,
    val modifiers: ParameterModifiers,
    @JvmField val metadata: List<Annotation>?, private val reference: KCallable<*>, private val setter: Boolean,
) : KParameter {
    override val type get() = if (!modifiers.hasMarkedType || !fullReferences) token
        else declared().type
    override val kind get() = modifiers.kind
    override val isOptional get() = modifiers.isOptional
    val overrideDefault get() = modifiers.overrideDefault
    val objectReceiver get() = modifiers.objectReceiver
    val anyErasure get() = modifiers.anyErasure
    override val isVararg get() = modifiers.isVararg
    override val annotations get() = metadata ?: declared().annotations
    private fun declared() = (if (setter) (reference as KMutableProperty<*>).setter else reference).parameters[index]

    // A weak registry can rebuild the declaration while its old callBy keys are still in use.
    // The unbound reference identifies the class loader and JVM signature. Setters reuse property references.
    override fun equals(other: Any?) = this === other || (other is ParameterMetadata &&
        index == other.index && setter == other.setter && reference == other.reference)
    override fun hashCode() = 31 * reference.name.hashCode() + index
    override fun toString() = name ?: kind.name
}

/** Reflection can advertise a substituted type while the actual JVM declaration accepts a wider one. */
internal class ErasedParameter(
    index: Int, name: String?, type: KType, modifiers: ParameterModifiers,
    annotations: List<Annotation>?, reference: KCallable<*>, setter: Boolean,
    @JvmField val direct: Class<*>?, @JvmField val defaults: Class<*>?,
) : ParameterMetadata(index, name, type, modifiers, annotations, reference, setter)
