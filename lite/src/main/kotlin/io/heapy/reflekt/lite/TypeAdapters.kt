@file:Suppress("NO_REFLECTION_IN_CLASS_PATH")

package io.heapy.reflekt.lite

import io.heapy.reflekt.*
import io.heapy.reflekt.invocation.hasOverrideDefault
import kotlin.reflect.*
import kotlinx.reflect.lite.KParameter as LiteParameter
import kotlinx.reflect.lite.KType as LiteType
import kotlinx.reflect.lite.KTypeParameter as LiteTypeParameter
import kotlinx.reflect.lite.KVariance as LiteVariance

internal data class TypeAdapter(val source: KType) : LiteType {
    override val classifier get() = when (val type = source.classifier) {
        is KClass<*> -> liteClass(type.java)
        is KTypeParameter -> TypeParameterAdapter(type)
        else -> null
    }
    override val arguments get() = source.arguments.map {
        kotlinx.reflect.lite.KTypeProjection(it.variance?.let { v -> LiteVariance.valueOf(v.name) }, it.type?.let(::TypeAdapter))
    }
    override val isMarkedNullable get() = source.isMarkedNullable
}

internal data class TypeParameterAdapter(val source: KTypeParameter) : LiteTypeParameter {
    override val name get() = source.name
    override val variance get() = LiteVariance.valueOf(source.variance.name)
    override val upperBounds get() = source.upperBounds.map(::TypeAdapter)
    override val isReified get() = source.isReified
}

internal data class ParameterAdapter(val source: KParameter) : LiteParameter {
    override val index get() = source.index
    override val name get() = source.name
    override val kind get() = LiteParameter.Kind.valueOf(source.kind.name)
    val overrideDefault get() = source.hasOverrideDefault()
    override val isOptional get() = source.isOptional && !overrideDefault
    override val isVararg get() = source.isVararg
    override val type get() = TypeAdapter(source.type)
}
