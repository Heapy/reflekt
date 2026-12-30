package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.name.Name

internal expect val membersByMetadataName: Boolean

/** Both direct references and indexed registration must preserve this iteration order. */
internal fun IrClass.sortMembers(rows: MutableList<IrOverridableDeclaration<*>>) {
    if (rows.size < 2) return
    if (!membersByMetadataName) {
        // Descriptor-based Full groups declared and inherited members separately.
        rows.sortWith(compareBy({ it.isFakeOverride }, { it is IrSimpleFunction }, { it.name.asString() }))
        return
    }
    val positions = metadataNames()
    rows.sortWith(compareBy({ positions[it.name] ?: Int.MAX_VALUE }, { it.isFakeOverride }, { it is IrProperty }))
}

// Full 2.5 groups by the first occurrence of each metadata name, walking supertypes depth-first.
private fun IrClass.metadataNames(): Map<Name, Int> {
    val positions = HashMap<Name, Int>()
    val seen = HashSet<IrClass>()

    fun visit(owner: IrClass) {
        if (!seen.add(owner)) return
        owner.forEachDeclaredMember { positions.putIfAbsent(it.name, positions.size) }
        for (base in owner.superTypes) base.classOrNull?.owner?.let(::visit)
    }

    visit(this)
    return positions
}

// Kotlin metadata stores functions and properties in separate lists.
internal inline fun IrClass.forEachDeclaredMember(visit: (IrOverridableDeclaration<*>) -> Unit) {
    for (row in declarations)
        if (row is IrSimpleFunction && !row.isFakeOverride && row.isInstanceMethod()) visit(row)
    for (row in declarations)
        if (row is IrProperty && !row.isFakeOverride) visit(row)
}
