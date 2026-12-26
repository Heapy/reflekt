package io.heapy.reflekt.index

import io.heapy.reflekt.*
import io.heapy.reflekt.resolution.ConstructorResolver
import io.heapy.reflekt.resolution.MemberResolver
import kotlin.reflect.*

public class TypeEntry internal constructor(
    val type: KClass<*>,
    val annotations: List<String>,
    val ancestors: List<String>,
    val instance: (() -> Any)?,
    val modifiers: ClassModifiers,
    constructors: ((MetadataBuilder) -> Unit)?,
    initialize: (MetadataBuilder) -> Unit,
) {
    // Generic constructors share their owner's type parameters with the other declarations.
    internal val members by lazy { MemberResolver(buildMetadata(initialize)) }
    internal val constructors by lazy { ConstructorResolver(if (constructors == null) details else buildMetadata(constructors)) }
    val constructorDetails get() = constructors.metadata
    val details get() = members.metadata
    fun has(flag: Int) = modifiers.has(flag)
}

public class FunctionEntry internal constructor(val function: KFunction<*>, val annotations: List<String>, val signature: KType)
