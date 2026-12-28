package io.heapy.reflekt.index

import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.*
import io.heapy.reflekt.model.*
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
    internal val members by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val builder = MetadataBuilder()
        initialize(builder)
        val table = builder.buildFor(type, modifiers) { indexedEntry(it)?.details }
        val unindexed = table.completeness.bits and UNINDEXED_PARENT != 0
        MemberResolver(table, unindexed && Registry.of(type.java).fallback != null)
    }
    // Generic constructors share their owner's type parameters. Each initializer captures only its source.
    internal val constructors by if (constructors == null)
        lazy(LazyThreadSafetyMode.PUBLICATION) { ConstructorResolver(details) }
    else lazy(LazyThreadSafetyMode.PUBLICATION) { ConstructorResolver(buildMetadata(constructors)) }
    public val constructorDetails: ClassMetadata get() = constructors.metadata
    public val details: ClassMetadata get() = members.metadata
    public fun has(flag: Int): Boolean = modifiers.has(flag)

    internal fun selectMembers(operation: ClassOperation): List<KCallable<*>>? {
        val resolver = members
        if (resolver.checkContext && !operation.declaredOnly && !operation.statics && Registry.context().fallback != null)
            return null
        return resolver.select(operation)
    }

    // Keep the published table one read from its owner. Only a name query builds it.
    @Volatile private var names: Map<String, GeneratedFunction?>? = null
    internal fun unique(name: String): GeneratedFunction? = (names ?: loadNames())[name]

    private fun loadNames(): Map<String, GeneratedFunction?> {
        val resolver = members
        return Registry.serialize(resolver) {
            val existing = names
            if (existing != null) return@serialize existing
            val table = resolver.uniqueNames()
            names = table
            table
        }
    }
}

public class FunctionEntry internal constructor(
    public val function: KFunction<*>, public val annotations: List<String>, public val signature: KType,
)
