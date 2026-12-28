package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.emittedByMembers
import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.analysis.IndexOrigin
import io.heapy.reflekt.plugin.analysis.LiteralTarget
import io.heapy.reflekt.plugin.recognition.*
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PRIVATE
import org.jetbrains.kotlin.ir.util.*

internal sealed interface Specialization {
    sealed interface Constant : Specialization {
        class Flag(val value: Boolean) : Constant
        class Name(val value: String) : Constant
        class Visibility(val entry: String) : Constant
    }
    data object MEMBERS : Specialization
    data object UNINDEXED_MEMBERS : Specialization
    data object CONSTRUCT : Specialization
    data object DENIED_CONSTRUCT : Specialization
    data object DEPENDENCY_CONSTRUCT : Specialization
    data object FACTORY : Specialization
    data object DEPENDENCY_FACTORY : Specialization
    data object CLASS_OF : Specialization
    data object IS_INSTANCE : Specialization
    data object SAFE_CAST : Specialization
    data object SINGLETON : Specialization
    data object LIVE_PARENTS : Specialization
}

/** Choose a shorter path only when its facts survive dependency and incremental edits. */
internal fun LiteralTarget.specialize(disabled: Set<Optimization>, requireSelection: Boolean = false): Specialization? {
    if (!stable()) return guardedMembers()
    // An unindexed declaration has no alternate provider. Its lowering is mandatory.
    val skip = if (origin == IndexOrigin.UNINDEXED) emptySet() else disabled
    val query = query
    if (Optimization.CONSTANT_FOLDING !in skip) foldConstant()?.let { return it }
    if (lite) return null
    if (query == ClassOperation.CREATE_INSTANCE) return creation(skip)
    if (rule == Rule.Intrinsic.CONSTRUCTOR) return factory(skip)
    if (type.isFromJava() && rule is Rule.ClassQuery) return null
    if (query?.emittedByMembers == true && (requireSelection || Optimization.QUERY_SPECIALIZATION !in skip)) {
        return if (query.transitive) Specialization.LIVE_PARENTS else Specialization.MEMBERS
    }
    if (Optimization.DIRECT_INVOCATION in skip && !type.isFromJava()) return null
    return invocation()
}

// An excluded child can retain its compiled rows only when no live fallback is available.
private fun LiteralTarget.guardedMembers(): Specialization? =
    if (origin == IndexOrigin.UNINDEXED && linksMembers && !lite) Specialization.UNINDEXED_MEMBERS else null

private fun LiteralTarget.factory(skip: Set<Optimization>): Specialization? = when {
    !uniqueFactory -> null
    origin == IndexOrigin.DEPENDENCY -> Specialization.DEPENDENCY_FACTORY
    Optimization.DIRECT_INVOCATION in skip -> null
    else -> Specialization.FACTORY
}

private fun LiteralTarget.creation(skip: Set<Optimization>): Specialization? = when {
    invalidDependency -> Specialization.DEPENDENCY_CONSTRUCT
    constructor == null -> null
    // A public nested JVM class can be accessible even when its enclosing class is private.
    type.visibility == PRIVATE -> Specialization.DENIED_CONSTRUCT
    type.isFromJava() -> Specialization.CONSTRUCT
    // A plain Kotlin dependency may have no index, so its direct fallback is mandatory.
    origin == IndexOrigin.DEPENDENCY -> Specialization.DEPENDENCY_CONSTRUCT
    Optimization.DIRECT_INVOCATION in skip -> null
    else -> Specialization.CONSTRUCT
}

private val ClassOperation.transitive: Boolean
    get() = this == ClassOperation.ALL_SUPERCLASSES || this == ClassOperation.ALL_SUPERTYPES

private fun LiteralTarget.stable(): Boolean {
    val operation = query ?: return true
    return when (origin) {
        IndexOrigin.DEPENDENCY -> operation == ClassOperation.CREATE_INSTANCE
        // Private members and nested visibility are invisible to Kotlin ABI tracking.
        IndexOrigin.MODULE -> !operation.emittedByMembers
        // A local class can inherit from a replaceable dependency.
        IndexOrigin.FILE -> !operation.transitive && !linksMembers
        IndexOrigin.UNINDEXED -> !linksMembers
    }
}

private fun LiteralTarget.invocation(): Specialization? = when (rule) {
    Rule.Intrinsic.CLASS_OF -> Specialization.CLASS_OF
    Rule.Intrinsic.IS_INSTANCE -> Specialization.IS_INSTANCE
    is Rule.Helper -> when (rule.literal) {
        LiteralOperation.SAFE_CAST -> Specialization.SAFE_CAST
        LiteralOperation.LITE_CLASS, null -> null
    }
    is Rule.ClassQuery -> if (rule.operation == ClassOperation.OBJECT_INSTANCE) Specialization.SINGLETON else null
    else -> null
}
