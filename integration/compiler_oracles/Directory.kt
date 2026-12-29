package boundary

import kotlin.reflect.KFunction2

class Directory(val id: String) {
    internal fun resolve(code: Int): Int = code
    suspend fun active(): Boolean = true
    @JvmName("displayName") fun name() = id
    @get:JvmName("lookupLabel") val label get() = id
    var revision = 0
    fun <T : CharSequence> append(part: T) = part
}

// The defining module can publish a key to an internal function.
val resolver: KFunction2<Directory, Int, Int> = Directory::resolve

class Column<T : CharSequence>(val text: T) {
    fun update(value: T): T = value
}

@JvmInline
value class NumberKey(val raw: Int) {
    fun text() = raw.toString()
}

@JvmRecord
data class Label(val value: String)

open class Base {
    open fun identify(): Any = ""
}
class Entry : Base() {
    override fun identify(): String = "entry"
}
