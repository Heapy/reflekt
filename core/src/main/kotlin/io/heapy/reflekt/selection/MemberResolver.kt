package io.heapy.reflekt.selection

import io.heapy.reflekt.access.CheckedHandles
import io.heapy.reflekt.access.expose
import io.heapy.reflekt.access.isContextProperty
import io.heapy.reflekt.access.requiresView
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.UNINDEXED_PARENT
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.*

/** A plan may retain canonical declarations only. Project restricted handles on each read. */
internal class Selection(metadata: ClassMetadata, operation: ClassOperation) {
    private val references: List<KCallable<*>>
    private val restricted: IntArray?

    init {
        var positions: MutableList<Int>? = null
        references = buildList {
            for (fn in metadata.functions.values) {
                if (!operation.includes(fn)) continue
                if (metadata.requiresView(fn)) {
                    if (positions == null) positions = ArrayList()
                    positions.add(size)
                }
                add(fn.reference)
            }
        }
        restricted = positions?.toIntArray()
    }

    private fun ClassOperation.includes(fn: GeneratedFunction): Boolean {
        if (this == ClassOperation.CONSTRUCTORS) return fn.isConstructor
        return !fn.isConstructor && (!declaredOnly || fn.isDeclared) &&
            (if (statics) fn.isStatic else !fn.isStatic || extensions == null) &&
            (extensions == null || extensions == fn.isExtension && !fn.isContextProperty()) &&
            accepts(fn.reference)
    }

    fun read(metadata: ClassMetadata): List<KCallable<*>> {
        val positions = restricted ?: return references
        return buildList(references.size) {
            addAll(references)
            for (i in positions) set(i, metadata.expose(references[i]))
        }
    }
}

internal typealias NameTables = Pair<Map<String, GeneratedFunction?>, Map<String, GeneratedFunction>?>

internal class MemberResolver(@JvmField val metadata: ClassMetadata, private val fallback: Boolean) {
    // Only the owner policy is stable. A child loader can supply its own fallback for one query.
    @JvmField val checkContext = !fallback && metadata.completeness and UNINDEXED_PARENT != 0
    private val selections = ConcurrentHashMap<ClassOperation, Selection>(2)
    // TypeEntry publishes both tables with the same volatile write. Store declarations, never grants.
    private var restricted: Map<String, GeneratedFunction>? = null

    fun uniqueNames(): NameTables {
        if (!metadata.stableMembers) return emptyMap<String, GeneratedFunction?>() to null
        val names = uniqueNames(metadata.functions.values, { it.name }) { if (it.isConstructor) null else it }
        var guarded: MutableMap<String, GeneratedFunction>? = null
        for (entry in names.entries) {
            val fn = entry.value ?: continue
            if (metadata.requiresView(fn)) {
                if (guarded == null) guarded = HashMap()
                guarded[entry.key] = fn
                entry.setValue(null)
            }
        }
        return names to guarded
    }

    fun install(candidate: NameTables): Map<String, GeneratedFunction?> {
        restricted = candidate.second
        return candidate.first
    }

    fun restricted(name: String): KCallable<*>? {
        val declaration = restricted?.get(name) ?: return null
        return CheckedHandles.create(metadata, declaration)
    }

    fun select(operation: ClassOperation): List<KCallable<*>>? {
        val statics = operation.statics
        if (statics && !metadata.knowsStatics || !statics && !metadata.covers(operation, fallback)) return null
        val cached = selections[operation]
        if (cached != null) return cached.read(metadata)
        val selection = Selection(metadata, operation)
        return (selections.putIfAbsent(operation, selection) ?: selection).read(metadata)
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
