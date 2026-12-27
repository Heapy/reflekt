package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry

import java.util.Collections
import kotlin.reflect.KClass

/** Complete ancestry against the loaded providers. A dependency may have changed since the child was compiled. */
internal class Hierarchy(entries: Collection<TypeEntry>) {
    private val byAncestor: Map<String, List<TypeEntry>>

    init {
        val result = mutableMapOf<String, MutableList<TypeEntry>>()
        val declarations = entries.associateBy { it.type.qualifiedName }
        val visited = mutableSetOf<String>()
        for (entry in entries) {
            visited.clear()
            fun visit(type: TypeEntry) {
                for (name in type.ancestors) {
                    if (!visited.add(name)) continue
                    val parent = declarations[name]
                    if (parent != null && !parent.type.javaObjectType.isAssignableFrom(entry.type.javaObjectType)) continue
                    result.getOrPut(name, ::mutableListOf).add(entry)
                    if (parent != null && parent !== type) visit(parent)
                }
            }
            visit(entry)
        }
        // This local map has no other owner. Freeze each bucket without copying the entire index.
        for (group in result.entries) group.setValue(Collections.unmodifiableList(group.value))
        byAncestor = result
    }

    operator fun get(base: KClass<*>): List<TypeEntry> = byAncestor[base.qualifiedName].orEmpty()
}
