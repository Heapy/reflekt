package io.heapy.reflekt.index

/**
 * The JVM stores the superclass separately. Only an unindexed class with both
 * kinds of parent and no Full mirror needs its position from Kotlin metadata.
 * Cache the ordinal, never a mirror or an annotation from the declaring loader.
 */
internal object SuperclassPosition : ClassCache<Int>() {
    override fun compute(type: Class<*>): Int {
        val base = type.superclass ?: return 0
        val count = type.interfaces.size
        val metadata = type.getAnnotation(Metadata::class.java)
        val position = metadata?.let { read(it, base) }
        if (position != null && position <= count) return position
        return if (base == Any::class.java) count else 0
    }

    // Both supported K2 versions use the zero marker and inline Class.supertype
    // records. Unsupported encodings and incomplete records fall back to JVM order.
    internal fun read(metadata: Metadata, base: Class<*>): Int? {
        if (metadata.kind != 1) return null
        val parts = metadata.data1
        val first = parts.firstOrNull() ?: return null
        if (!first.startsWith('\u0000')) return null
        val data = if (parts.size == 1) first else parts.joinToString("")
        return try {
            ClassHeader(data).position(base, metadata.data2)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

// Read only the JVM string table and the direct type classifiers. The order
// of strings in data2 alone is ambiguous when a bound mentions a parent.
private class ClassHeader(private val data: String) {
    private var cursor = 1

    fun position(base: Class<*>, names: Array<String>): Int? {
        val tableEnd = end(data.length)
        // JvmNameResolverBase stores these names as predefined string IDs.
        val predefined = when (base) {
            Any::class.java -> 0
            Throwable::class.java -> 3
            Number::class.java -> 4
            Enum::class.java -> 16
            else -> null
        }
        val id = predefined?.let { builtin(tableEnd, it) }
        cursor = tableEnd
        val descriptor = "L" + base.name.replace('.', '/') + ";"
        var index = 0
        while (true) {
            val limit = message(6, data.length) ?: return null // Class.supertype
            val name = integer(6, limit) ?: return null // Type.class_name
            val symbol = names.getOrNull(name) ?: return null
            if (name == id || symbol == descriptor) return index
            cursor = limit
            index++
        }
    }

    private fun builtin(limit: Int, predefined: Int): Int? {
        var index = 0
        while (true) {
            val next = message(1, limit) ?: return null // StringTableTypes.record
            val start = cursor
            if (integer(2, next) == predefined) return index
            cursor = start
            val range = integer(1, next) ?: 1
            require(range > 0 && range <= Int.MAX_VALUE - index)
            index += range
            cursor = next
        }
    }

    private fun integer(field: Int, limit: Int) =
        if (find(field shl 3, limit)) number(limit) else null

    private fun message(field: Int, limit: Int) =
        if (find((field shl 3) or 2, limit)) end(limit) else null

    // Only varints and length-delimited fields occur at these message levels.
    // Never advance past the enclosing message.
    private fun find(tag: Int, limit: Int): Boolean {
        while (cursor < limit) {
            val current = number(limit)
            require(current >= 8)
            if (current == tag) return true
            when (current and 7) {
                0 -> number(limit)
                2 -> cursor = end(limit)
                else -> throw IllegalArgumentException()
            }
        }
        return false
    }

    private fun end(limit: Int): Int {
        val size = number(limit)
        require(size <= limit - cursor)
        return cursor + size
    }

    private fun number(limit: Int): Int {
        var value = 0
        var shift = 0
        while (cursor < limit) {
            val byte = data[cursor++].code
            require(byte <= 255 && (shift < 28 || byte < 8))
            value = value or ((byte and 127) shl shift)
            if (byte < 128) return value
            shift += 7
        }
        throw IllegalArgumentException()
    }
}
