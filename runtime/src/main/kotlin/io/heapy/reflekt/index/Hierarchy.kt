package io.heapy.reflekt.index

import io.heapy.reflekt.TypeEntry
import io.heapy.reflekt.indexedIsSubclassOf
import kotlin.reflect.KClass

/** Complete ancestry against the loaded providers. A dependency may have changed since the child was compiled. */
internal class Hierarchy(entries: Collection<TypeEntry>) {
    private val byAncestor = mutableMapOf<String, MutableList<TypeEntry>>()

    init {
        val declarations = entries.associateBy { it.type.qualifiedName }
        val visited = mutableSetOf<String>()
        for (entry in entries) {
            visited.clear()
            fun visit(type: TypeEntry) {
                for (name in type.ancestors) {
                    if (!visited.add(name)) continue
                    val parent = declarations[name]
                    if (parent != null && !indexedIsSubclassOf(entry.type, parent.type)) continue
                    byAncestor.getOrPut(name, ::mutableListOf).add(entry)
                    if (parent != null && parent !== type) visit(parent)
                }
            }
            visit(entry)
        }
    }

    operator fun get(base: KClass<*>): List<TypeEntry> = byAncestor[base.qualifiedName].orEmpty()
}
