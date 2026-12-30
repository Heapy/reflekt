package io.heapy.reflekt.invocation

import io.heapy.reflekt.model.*
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*

internal open class ParameterMetadata(
    override val index: Int, override val name: String?, @JvmField val token: KType,
    @JvmField val bits: Int,
    @JvmField val metadata: List<Annotation>?, private val reference: KCallable<*>, private val setter: Boolean,
) : KParameter {
    final override val kind get() = parameterKind(bits)
    final override val isOptional get() = bits and PARAMETER_OPTIONAL != 0
    val overrideDefault get() = bits and PARAMETER_OVERRIDE_DEFAULT != 0
    val objectReceiver get() = bits and PARAMETER_OBJECT_RECEIVER != 0
    val hasMarkedType get() = bits and PARAMETER_MARKED_TYPE != 0
    val anyErasure get() = bits and PARAMETER_ANY_ERASURE != 0
    val unboxesValue get() = bits and PARAMETER_UNBOXES_VALUE != 0
    final override val isVararg get() = bits and PARAMETER_VARARG != 0

    override val type get() = if (!hasMarkedType || !fullReferences) token
        else declared().type
    override val annotations get() = DeferredAnnotations.materialize(metadata) ?: declared().annotations
    fun boundAnnotations(): List<Annotation> {
        if (metadata is DeferredAnnotations && reference is KProperty<*> &&
            reference is CallableReference && reference.owner is KClass<*>) return metadata.read(descriptor = true)
        return annotations
    }
    private fun declared() = (if (setter) (reference as KMutableProperty<*>).setter else reference).parameters[index]

    fun withVariableHeaders(variables: DescriptorVariables, describe: () -> Unit): ParameterMetadata =
        object : ParameterMetadata(index, name, token, bits, metadata, reference, setter) {
            override val type get(): KType {
                if (kind != KParameter.Kind.INSTANCE) variables.prepare()
                // Each read owns a descriptor. Comparing two uses resolves their
                // classifiers, even when both came from the same parameter key.
                return variables.expose(token)
            }
            override fun toString() = super.toString().also { describe() }
        }

    fun withAnnotationBatch(batch: (DeferredAnnotations) -> Unit): ParameterMetadata {
        val rows = metadata ?: return this
        if (kind == KParameter.Kind.INSTANCE) return this
        val view = DeferredAnnotations(batch, { if (rows is DeferredAnnotations) rows.read(descriptor = true) }) {
            if (rows is DeferredAnnotations) rows.values else rows
        }
        return if (this is ErasedParameter)
            ErasedParameter(index, name, token, bits, view, reference, setter, direct, defaults)
        else ParameterMetadata(index, name, token, bits, view, reference, setter)
    }

    // A weak registry can rebuild the declaration while its old callBy keys are still in use.
    // The unbound reference identifies the class loader and JVM signature. Setters reuse property references.
    override fun equals(other: Any?) = this === other || (other is ParameterMetadata &&
        index == other.index && setter == other.setter && reference == other.reference)
    override fun hashCode() = 31 * reference.name.hashCode() + index
    override fun toString() = name ?: kind.name
}

/** Reflection can advertise a substituted type while the actual JVM declaration accepts a wider one. */
internal class ErasedParameter(
    index: Int, name: String?, type: KType, bits: Int,
    annotations: List<Annotation>?, reference: KCallable<*>, setter: Boolean,
    @JvmField val direct: Class<*>?, @JvmField val defaults: Class<*>?,
) : ParameterMetadata(index, name, type, bits, annotations, reference, setter)
