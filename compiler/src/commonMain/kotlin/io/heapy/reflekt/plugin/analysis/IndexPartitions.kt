package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable

// Leave headroom for JVM method bodies, constant pool entries and modified UTF-8 annotation values.
// A UTF-16 code unit needs at most three bytes in a classfile, including each half of a surrogate pair.
private const val DECLARATIONS_PER_PROVIDER = 96
private const val NAME_CHARACTERS = 21_000

private fun FileIndex.names(): String =
    classes.joinToString("\n") { requireNotNull(it.fqNameWhenAvailable).asString() }

/** A part is still emitted into the source IrFile, so incremental deletion drops every contributor. */
internal fun FileIndex.forEachPart(emit: (FileIndex, String, Int?) -> Unit) {
    if (classes.size + functions.size + properties.size <= DECLARATIONS_PER_PROVIDER) {
        val names = names()
        if (names.length <= NAME_CHARACTERS || classes.size <= 1) return emit(this, names, null)
    }

    var part = 0
    var first = 0
    while (first < classes.size) {
        val names = StringBuilder()
        var end = first
        while (end < classes.size && end - first < DECLARATIONS_PER_PROVIDER) {
            val name = requireNotNull(classes[end].fqNameWhenAvailable).asString()
            if (end > first && names.length + 1 + name.length > NAME_CHARACTERS) break
            if (end > first) names.append('\n')
            names.append(name)
            end++
        }
        emit(copy(classes = classes.subList(first, end), functions = emptyList(), properties = emptyList()),
            names.toString(), part++)
        first = end
    }
    for (group in properties.chunked(DECLARATIONS_PER_PROVIDER)) {
        emit(copy(classes = emptyList(), functions = emptyList(), properties = group), "", part++)
    }
    for (group in functions.chunked(DECLARATIONS_PER_PROVIDER)) {
        emit(copy(classes = emptyList(), functions = group, properties = emptyList()), "", part++)
    }
}
