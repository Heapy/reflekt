package io.heapy.reflekt.index

import io.heapy.reflekt.*
import io.heapy.reflekt.resolution.ConstructorResolver
import io.heapy.reflekt.resolution.MemberResolver
import kotlin.reflect.*

internal class TypeEntry(
    val type: KClass<*>,
    val annotations: List<String>,
    val ancestors: List<String>,
    val instance: (() -> Any)?,
    val modifiers: ClassModifiers,
    constructors: ((MetadataBuilder) -> Unit)?,
    initialize: (MetadataBuilder) -> Unit,
) {
    // Generic constructors share their owner's type parameters with the other declarations.
    val members by lazy { MemberResolver(buildMetadata(initialize)) }
    val constructors by lazy { ConstructorResolver(if (constructors == null) details else buildMetadata(constructors)) }
    val constructorDetails get() = constructors.metadata
    val details get() = members.metadata
    fun has(flag: Int) = modifiers.has(flag)
}

internal data class FunctionEntry(val function: KFunction<*>, val annotations: List<String>, val signature: KType) {
    fun matches(expected: KType) = signature.matchesSignature(expected)
}
