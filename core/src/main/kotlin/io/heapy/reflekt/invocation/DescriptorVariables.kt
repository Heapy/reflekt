package io.heapy.reflekt.invocation

import java.util.Collections
import kotlin.reflect.*

// Linking inspects the declaration without exposing bounds. Only descriptor
// calls need a second, lazily prepared view of the same type parameters.
internal open class MethodVariables protected constructor(@JvmField val source: List<KTypeParameter>) {
    companion object {
        val Empty = MethodVariables(emptyList())
        fun plain(source: List<KTypeParameter>) = if (source.isEmpty()) Empty else MethodVariables(source)
    }
}

// A descriptor substitutes all method bounds on the first read of a result
// or value parameter type. Parameter enumeration and instance types stay cold.
internal abstract class DescriptorVariables(
    source: List<KTypeParameter>, private val signature: KType, val boundOnly: Boolean,
) : MethodVariables(source) {

    private val resolved by lazy(LazyThreadSafetyMode.PUBLICATION) {
        for (variable in source) readBoundHeaders(variable)
    }
    val result by lazy(LazyThreadSafetyMode.PUBLICATION) { expose(requireNotNull(signature.arguments.last().type)) }

    fun prepare() = resolved
    abstract fun expose(token: KType): KType

    // Choosing an inline-class adapter inspects each direct classifier. A use such
    // as List<T> does not resolve T. Substitution of method variables happens first.
    private val caller by lazy(LazyThreadSafetyMode.PUBLICATION) {
        prepare()
        for (argument in signature.arguments) argument.readVariable()
    }

    fun prepareCaller() = caller

    fun prepareDefault(index: Int) {
        prepare()
        signature.arguments[index].readVariable()
    }

    private fun KTypeProjection.readVariable() {
        val variable = type?.classifier as? KTypeParameter ?: return
        readBoundHeaders(variable)
    }

    // Both an explicit description and a missing-key error render the receiver first.
    fun describe(slots: List<KParameter>) {
        val receiver = slots.firstOrNull() as? ParameterMetadata
        if (receiver?.kind == KParameter.Kind.INSTANCE) {
            for (argument in receiver.token.arguments) argument.readVariable()
        }
        prepare()
    }

    // Keep internal projection and binding on raw tokens. With Full installed
    // the native parameter keys already perform substitution on type access.
    fun keys(slots: List<KParameter>): List<KParameter> {
        val describe = { describe(slots) }
        return Collections.unmodifiableList(slots.map {
            if (it is ParameterMetadata) it.withVariableHeaders(this, describe) else it
        })
    }

    companion object {
        fun deferred(source: KTypeParameter): KTypeParameter = DescriptorParameter.deferred(source)

        // Preserve the original parameter identity for unbounded projections.
        // A nested class can still be observable under a bootstrap type such as List.
        fun hasHeaders(variable: KTypeParameter): Boolean = variable.upperBounds.any { it.hasBoundHeader() }

        private fun KType.hasBoundHeader(): Boolean {
            val type = (classifier as? KClass<*>)?.java ?: return false
            return type.classLoader != null || arguments.any { it.type?.hasBoundHeader() == true }
        }

        fun readBoundHeaders(variable: KTypeParameter) {
            for (bound in variable.upperBounds) bound.readBoundType()
        }

        private fun KType.readBoundType() {
            val type = (classifier as? KClass<*>)?.java ?: return
            if (type.classLoader != null) type.getAnnotation(Metadata::class.java)
            for (argument in arguments) argument.type?.readBoundType()
        }
    }
}

/** Resolve an exposed descriptor variable at the same point as Full. */
public fun indexedClassifier(type: KType): KClassifier? = type.classifier.also {
    if (it is DescriptorParameter) it.prepare()
}
