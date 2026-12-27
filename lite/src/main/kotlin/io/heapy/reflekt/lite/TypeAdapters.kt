@file:Suppress("NO_REFLECTION_IN_CLASS_PATH")

package io.heapy.reflekt.lite

import io.heapy.reflekt.invocation.hasOverrideDefault
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*
import kotlinx.reflect.lite.KParameter as LiteParameter
import kotlinx.reflect.lite.KType as LiteType
import kotlinx.reflect.lite.KTypeParameter as LiteTypeParameter
import kotlinx.reflect.lite.KTypeProjection as LiteProjection
import kotlinx.reflect.lite.KVariance as LiteVariance

internal open class TypeAdapter(val source: KType) : LiteType {
    override val classifier get() = when (val type = source.classifier) {
        is KClass<*> -> liteClass(type.java)
        is KTypeParameter -> TypeParameterAdapter(type)
        else -> null
    }
    override val arguments: List<LiteProjection> get() {
        val args = source.arguments
        return when (args.size) {
            0 -> emptyList()
            1 -> listOf(args[0].adapt())
            else -> buildList(args.size) { for (arg in args) add(arg.adapt()) }
        }
    }
    override val isMarkedNullable get() = source.isMarkedNullable
    protected open fun nested(type: KType): TypeAdapter = TypeAdapter(type)
    private fun KTypeProjection.adapt() =
        LiteProjection(variance?.let { LiteVariance.valueOf(it.name) }, type?.let(::nested))

    override fun equals(other: Any?) = this === other || other is TypeAdapter && source == other.source
    override fun hashCode() = source.hashCode()
    override fun toString() = "TypeAdapter(source=$source)"
}

// Only a generated signature owns a stable view. No receiver or class loader becomes a global cache key.
internal class SignatureType(source: TypeReference, private val publication: Any) : TypeAdapter(source) {
    private val parameter = (source.classifier as? KTypeParameter)?.let(::TypeParameterAdapter)
    @Volatile private var projections: List<LiteProjection>? = null
    override val classifier get() = parameter ?: super.classifier
    override val arguments get() = projections ?: loadArguments()
    override fun nested(type: KType) = if (type is TypeReference) SignatureType(type, publication) else TypeAdapter(type)

    private fun loadArguments(): List<LiteProjection> {
        val view = super.arguments
        return synchronized(publication) { projections ?: view.also { projections = it } }
    }
}

internal data class TypeParameterAdapter(val source: KTypeParameter) : LiteTypeParameter {
    override val name get() = source.name
    override val variance get() = LiteVariance.valueOf(source.variance.name)
    override val upperBounds get() = source.upperBounds.map(::TypeAdapter)
    override val isReified get() = source.isReified
}

// Reject distinct visible positions before comparing the source declaration and its owner.
internal data class ParameterAdapter(override val index: Int, val source: KParameter) : LiteParameter {
    override val name get() = source.name
    override val kind get() = LiteParameter.Kind.valueOf(source.kind.name)
    val overrideDefault get() = source.hasOverrideDefault()
    override val isOptional get() = source.isOptional && !overrideDefault
    override val isVararg get() = source.isVararg
    override val type get() = TypeAdapter(source.type)
}
