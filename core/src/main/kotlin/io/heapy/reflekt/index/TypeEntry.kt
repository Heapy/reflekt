package io.heapy.reflekt.index

import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.ClassModifiers
import io.heapy.reflekt.selection.ConstructorResolver
import io.heapy.reflekt.selection.MemberResolver
import kotlin.reflect.*

public class TypeEntry internal constructor(
    public val type: KClass<*>,
    public val annotations: List<String>,
    public val ancestors: List<String>,
    public val instance: (() -> Any)?,
    public val modifiers: ClassModifiers,
    constructors: ((MetadataBuilder) -> Unit)?,
    initialize: (MetadataBuilder) -> Unit,
) {
    // Resolving an annotation can initialize an enum whose class initializer reads this metadata.
    // Build outside monitors and keep the first complete result, including after recursive reads.
    internal val members by lazy(LazyThreadSafetyMode.PUBLICATION) { MemberResolver(buildMetadata(initialize)) }
    internal val constructors by lazy(LazyThreadSafetyMode.PUBLICATION) {
        // Generic constructors share their owner's type parameters with the other declarations.
        ConstructorResolver(if (constructors == null) details else buildMetadata(constructors))
    }
    public val constructorDetails: ClassMetadata get() = constructors.metadata
    public val details: ClassMetadata get() = members.metadata
    public fun has(flag: Int): Boolean = modifiers.has(flag)
}

public class FunctionEntry internal constructor(
    public val function: KFunction<*>, public val annotations: List<String>, public val signature: KType,
)
