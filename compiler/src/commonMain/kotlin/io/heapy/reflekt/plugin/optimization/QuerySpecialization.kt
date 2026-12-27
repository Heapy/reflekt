package io.heapy.reflekt.plugin.optimization

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.analysis.IndexOrigin
import io.heapy.reflekt.plugin.analysis.LiteralTarget
import io.heapy.reflekt.plugin.recognition.*
import org.jetbrains.kotlin.ir.util.*

internal sealed interface Specialization {
    sealed interface Constant : Specialization {
        class Flag(val value: Boolean) : Constant
        class Name(val value: String) : Constant
        class Visibility(val entry: String) : Constant
    }
    data object MEMBERS : Specialization
    data object CONSTRUCT : Specialization
    data object FACTORY : Specialization
    data object CLASS_OF : Specialization
    data object IS_INSTANCE : Specialization
    data object CAST : Specialization
    data object SAFE_CAST : Specialization
    data object SINGLETON : Specialization
    data object LIVE_PARENTS : Specialization
}

/** Choose a shorter path only when its facts survive dependency and incremental edits. */
internal fun LiteralTarget.specialize(disabled: Set<Optimization>): Specialization? {
    if (!stable()) return null
    // An unindexed declaration has no alternate provider. Its lowering is mandatory.
    val skip = if (origin == IndexOrigin.UNINDEXED) emptySet() else disabled
    val query = query
    if (Optimization.CONSTANT_FOLDING !in skip) foldConstant()?.let { return it }
    if (lite) return null
    if (type.isFromJava() && rule is Rule.ClassQuery && query != ClassOperation.CREATE_INSTANCE) return null
    if (query?.emittedByMembers == true && Optimization.QUERY_SPECIALIZATION !in skip) {
        return if (query.transitive) Specialization.LIVE_PARENTS else Specialization.MEMBERS
    }
    if (Optimization.DIRECT_INVOCATION in skip && !type.isFromJava()) return null
    return invocation()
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
        IndexOrigin.FILE -> !operation.transitive
        IndexOrigin.UNINDEXED -> true
    }
}

private fun LiteralTarget.invocation(): Specialization? = when (rule) {
    Rule.Intrinsic.CLASS_OF -> Specialization.CLASS_OF
    Rule.Intrinsic.CONSTRUCTOR -> if (constructor != null && !type.isFromJava()) Specialization.FACTORY else null
    Rule.Intrinsic.IS_INSTANCE -> Specialization.IS_INSTANCE
    is Rule.Helper -> when (rule.literal) {
        LiteralOperation.CAST -> Specialization.CAST
        LiteralOperation.SAFE_CAST -> Specialization.SAFE_CAST
        LiteralOperation.LITE_CLASS, null -> null
    }
    is Rule.ClassQuery -> when (rule.operation) {
        ClassOperation.CREATE_INSTANCE -> if (constructor == null) null else Specialization.CONSTRUCT
        ClassOperation.OBJECT_INSTANCE -> Specialization.SINGLETON
        else -> null
    }
    else -> null
}
