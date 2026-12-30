package io.heapy.reflekt.metadata

import io.heapy.reflekt.invocation.DescriptorVariables
import io.heapy.reflekt.invocation.MethodVariables
import io.heapy.reflekt.invocation.fullReferences
import io.heapy.reflekt.model.FUNCTION_CONSTRUCTOR
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*

/** Only public token reads materialize class-variable descriptors. Substitution,
 * member linking and argument checks must continue to use the original types. */
internal class DescriptorSignature private constructor(
    source: List<KTypeParameter>, signature: KType, boundOnly: Boolean,
) : DescriptorVariables(source, signature, boundOnly) {
    override fun expose(token: KType): KType {
        if (fullReferences) return token
        if (token is DefinitelyNotNull) return DefinitelyNotNull(expose(token.raw))
        if (token !is TypeReference) return token
        val classifier = token.classifier
        if (classifier is KTypeParameter) {
            val variable = deferred(classifier)
            return TypeReference(variable, token.arguments, token.isMarkedNullable)
        }
        var copy: MutableList<KTypeProjection>? = null
        for ((i, argument) in token.arguments.withIndex()) {
            val nested = argument.type ?: continue
            val exposed = expose(nested)
            if (nested === exposed) continue
            if (copy == null) copy = token.arguments.toMutableList()
            copy[i] = KTypeProjection(argument.variance, exposed)
        }
        return if (copy == null) token else token.reproject(classifier, copy, token.isMarkedNullable) ?: token
    }

    companion object {
        fun variables(
            source: List<KTypeParameter>, signature: KType, flags: Int, jvmDispatch: Boolean,
            genericOwner: Boolean, property: Boolean,
        ): MethodVariables = when {
            flags and FUNCTION_CONSTRUCTOR != 0 || jvmDispatch && !property -> MethodVariables.plain(source)
            source.isEmpty() && !genericOwner -> MethodVariables.Empty
            // JVM properties switch to descriptors when their instance is captured.
            // Repeated reads through the same reference must share the exposed token.
            else -> DescriptorSignature(source, signature, boundOnly = jvmDispatch)
        }
    }
}
