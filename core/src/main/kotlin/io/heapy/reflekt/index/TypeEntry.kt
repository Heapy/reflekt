package io.heapy.reflekt.index

import io.heapy.reflekt.metadata.linking.buildFor
import io.heapy.reflekt.metadata.linking.activeHeader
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
    private val modifiers: Int,
    constructors: ((MetadataBuilder) -> Unit)?,
    initialize: (MetadataBuilder) -> Unit,
) : ClassModifiers {
    // Resolving an annotation can initialize an enum whose class initializer reads this metadata.
    // Build outside monitors and keep the first complete result, including after recursive reads.
    private val published by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val builder = MetadataBuilder()
        initialize(builder)
        val table = builder.buildFor(type, this, { indexedEntry(it)?.details }) { target ->
            val entry = indexedEntry(target) ?: return@buildFor null
            entry.activeHeader() ?: entry.details
        }
        val unindexed = table.completeness and UNINDEXED_PARENT != 0
        MemberResolver(table, unindexed && Registry.of(type.java).fallback != null)
    }
    @Volatile private var linked: MemberResolver? = null
    internal val members: MemberResolver get() = linked ?: linkMembers()

    private fun linkMembers(): MemberResolver {
        // Reentrant and concurrent initializers can finish in any order. Link only the one
        // selected by PUBLICATION. Repeating a link to the same declaration is idempotent.
        val winner = published
        winner.metadata.linkShared()
        linked = winner
        return winner
    }

    // Generic constructors share their owner's type parameters. Each initializer captures only its source.
    private val publishedConstructors by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ConstructorResolver(if (constructors == null) details else buildMetadata(constructors))
    }
    @Volatile private var linkedConstructors: ConstructorResolver? = null
    internal val constructors: ConstructorResolver get() = linkedConstructors ?: linkConstructors()

    private fun linkConstructors(): ConstructorResolver {
        val winner = publishedConstructors
        if (winner.metadata !== linked?.metadata) winner.metadata.linkShared()
        linkedConstructors = winner
        return winner
    }

    public val constructorDetails: ClassMetadata get() = constructors.metadata
    public val details: ClassMetadata get() = members.metadata
    override fun has(flag: Int): Boolean = modifiers and flag != 0

    public fun has(operation: ClassOperation): Boolean {
        require(operation.modifier != 0) { "$operation is not a class modifier" }
        return has(operation.modifier)
    }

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
        // Initializing members can recursively complete the name table.
        names?.let { return it }
        Publication.enterNames(resolver)
        val candidate = try {
            resolver.uniqueNames()
        } finally {
            Publication.leaveNames(resolver)
        }
        return synchronized(resolver) {
            names ?: resolver.install(candidate).also { names = it }
        }
    }
}

public class FunctionEntry internal constructor(
    public val function: KFunction<*>,
    public val annotations: List<String>,
    /** Absent for declarations that cannot participate in typed function queries. */
    public val signature: KType?,
    /** Independent of typed discovery. A synthetic reference may report a null owner. */
    public val completeFacade: Boolean,
    public val facade: KDeclarationContainer?,
)
