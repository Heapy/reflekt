package io.heapy.reflekt.resolution

import io.heapy.reflekt.*
import io.heapy.reflekt.access.expose
import io.heapy.reflekt.access.requiresGrant
import io.heapy.reflekt.invocation.GeneratedFunction
import io.heapy.reflekt.metadata.ClassMetadata
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.*

/** A plan may retain canonical declarations only. Project restricted handles on each read. */
internal class Selection private constructor(
    private val references: List<KCallable<*>>,
    private val restricted: IntArray?,
) {
    fun read(metadata: ClassMetadata): List<KCallable<*>> {
        val positions = restricted ?: return references
        return buildList(references.size) {
            addAll(references)
            for (i in positions) set(i, metadata.expose(references[i]))
        }
    }

    companion object {
        inline fun from(metadata: ClassMetadata, include: (GeneratedFunction) -> Boolean): Selection {
            var restricted: MutableList<Int>? = null
            val references = buildList {
                for (fn in metadata.functions.values) {
                    if (!include(fn)) continue
                    if (metadata.requiresGrant(fn)) {
                        (restricted ?: mutableListOf<Int>().also { restricted = it }).add(size)
                    }
                    add(fn.reference)
                }
            }
            return Selection(references, restricted?.toIntArray())
        }
    }
}

internal class MemberResolver(val metadata: ClassMetadata) {
    private val selections = ConcurrentHashMap<ClassOperation, Selection>(2)
    val byName by lazy {
        if (!metadata.completeness.members) emptyMap()
        else uniqueNames(metadata.functions.values, { it.name }) { fn ->
            fn.takeUnless { it.flags.isConstructor || metadata.requiresGrant(it) }
        }
    }

    fun select(operation: ClassOperation, kind: MemberKind): List<KCallable<*>>? {
        val statics = operation == ClassOperation.STATIC_FUNCTIONS || operation == ClassOperation.STATIC_PROPERTIES
        if (statics && !metadata.completeness.statics || !statics && !metadata.completeness.covers(kind)) return null
        return selections.getOrPut(operation) {
            Selection.from(metadata) { fn ->
                !fn.flags.isConstructor && (!operation.declaredOnly || fn.flags.isDeclared) &&
                    (if (statics) fn.flags.isStatic else !fn.flags.isStatic || operation.extensions == null) &&
                    (operation.extensions == null || operation.extensions == fn.flags.isExtension) &&
                    when (kind) {
                        MemberKind.MEMBERS -> true
                        MemberKind.FUNCTIONS -> fn.reference is KFunction<*>
                        MemberKind.PROPERTIES -> fn.reference is KProperty<*>
                    }
            }
        }.read(metadata)
    }
}

// Null also marks an overloaded name. Only a single unambiguous public handle can skip single().
internal inline fun <T, R : Any> uniqueNames(
    items: Collection<T>, name: (T) -> String, share: (T) -> R?,
): Map<String, R?> {
    val result = HashMap<String, R?>(items.size)
    for (item in items) {
        val key = name(item)
        result[key] = if (key in result) null else share(item)
    }
    return result
}
