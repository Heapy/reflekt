package io.heapy.reflekt.invocation

import java.util.Collections
import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter

// A descriptor substitutes all method bounds on the first read of a result
// or value parameter type. Parameter enumeration and instance types stay cold.
internal class DescriptorVariables(
    val source: List<KTypeParameter>,
) : AbstractList<KTypeParameter>() {
    override val size get() = source.size
    override fun get(index: Int) = source[index]

    private val resolved by lazy(LazyThreadSafetyMode.PUBLICATION) {
        for (variable in source) variable.readBoundHeaders()
    }

    fun prepare() = resolved

    // Keep internal projection and binding on raw tokens. With Full installed
    // the native parameter keys already perform substitution on type access.
    fun keys(slots: List<KParameter>): List<KParameter> = Collections.unmodifiableList(slots.map {
        if (it is ParameterMetadata && it.kind != KParameter.Kind.INSTANCE) it.withVariableHeaders(this) else it
    })

    private fun KTypeParameter.readBoundHeaders() {
        for (bound in upperBounds) bound.readBoundType()
    }

    private fun KType.readBoundType() {
        val type = (classifier as? KClass<*>)?.java ?: return
        if (type.classLoader != null) type.getAnnotation(Metadata::class.java)
        for (argument in arguments) argument.type?.readBoundType()
    }
}
