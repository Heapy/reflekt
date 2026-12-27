package io.heapy.reflekt.selection

import io.heapy.reflekt.access.expose
import io.heapy.reflekt.access.isContextProperty
import io.heapy.reflekt.access.requiresGrant
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.UNINDEXED_PARENT
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.*

/** A plan may retain canonical declarations only. Project restricted handles on each read. */
internal class Selection(metadata: ClassMetadata, include: (GeneratedFunction) -> Boolean) {
    private val references: List<KCallable<*>>
    private val restricted: IntArray?

    init {
        var positions: MutableList<Int>? = null
        references = buildList {
            for (fn in metadata.functions.values) {
                if (!include(fn)) continue
                if (metadata.requiresGrant(fn)) {
                    if (positions == null) positions = ArrayList()
                    positions.add(size)
                }
                add(fn.reference)
            }
        }
        restricted = positions?.toIntArray()
    }

    fun read(metadata: ClassMetadata): List<KCallable<*>> {
        val positions = restricted ?: return references
        return buildList(references.size) {
            addAll(references)
            for (i in positions) set(i, metadata.expose(references[i]))
        }
    }
}

internal class MemberResolver(val metadata: ClassMetadata, private val fallback: Boolean) {
    // Only the owner policy is stable. A child loader can supply its own fallback for one query.
    @JvmField val checkContext = !fallback && metadata.completeness.bits and UNINDEXED_PARENT != 0
    private val selections = ConcurrentHashMap<ClassOperation, Selection>(2)
    // TypeEntry publishes both tables with the same volatile write. Store declarations, never grants.
    private var restricted: Map<String, KCallable<*>>? = null

    fun uniqueNames(): Map<String, GeneratedFunction?> {
        if (!metadata.completeness.stableMembers) return emptyMap()
        val names = uniqueNames(metadata.functions.values, { it.name }) { it.takeUnless { it.flags.isConstructor } }
        var guarded: MutableMap<String, KCallable<*>>? = null
        for (entry in names.entries) {
            val fn = entry.value ?: continue
            if (metadata.requiresGrant(fn)) {
                if (guarded == null) guarded = HashMap()
                guarded[entry.key] = fn.reference
                entry.setValue(null)
            }
        }
        restricted = guarded
        return names
    }

    fun restricted(name: String): KCallable<*>? {
        val reference = restricted?.get(name) ?: return null
        return metadata.expose(reference)
    }

    fun select(operation: ClassOperation): List<KCallable<*>>? {
        val statics = operation.statics
        if (statics && !metadata.completeness.statics || !statics && !metadata.completeness.covers(operation, fallback)) return null
        return selections.getOrPut(operation) {
            Selection(metadata) { fn ->
                !fn.flags.isConstructor && (!operation.declaredOnly || fn.flags.isDeclared) &&
                    (if (statics) fn.flags.isStatic else !fn.flags.isStatic || operation.extensions == null) &&
                    (operation.extensions == null || operation.extensions == fn.flags.isExtension && !fn.isContextProperty()) &&
                    operation.accepts(fn.reference)
            }
        }.read(metadata)
    }
}

private fun ClassOperation.accepts(reference: KCallable<*>): Boolean =
    functions && reference is KFunction<*> || properties && reference is KProperty<*>

// Null also marks an overloaded name. Only a single unambiguous public handle can skip single().
public inline fun <T, R : Any> uniqueNames(
    items: Collection<T>, name: (T) -> String, share: (T) -> R?,
): MutableMap<String, R?> {
    val result = HashMap<String, R?>(items.size)
    for (item in items) {
        val key = name(item)
        result[key] = if (key in result) null else share(item)
    }
    return result
}

/** Never use null as the absence marker. A known missing primary constructor resolves to null. */
public object Unavailable
