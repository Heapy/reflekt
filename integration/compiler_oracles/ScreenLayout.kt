package boundary

enum class ViewMode { LIST, GRID }

open class Base {
    fun inherited() = token
    val token = "base"
    val zone = token
    open fun replace() = token
}

class Screen(val title: String, val size: Int) : Base() {
    var label: String? = title
    var count = size
    private val secret = "local"

    override fun replace() = title
    fun render(id: Int) = id.toString()
    internal suspend fun update(value: String? = null) = value
    private fun reset() = Unit
    fun render(id: String) = id
    fun label(id: Long) = "$label$id"
}

class Labels {
    context(code: String, scale: Int, _: Boolean)
    val amount: Int get() = scale * code.length

    context(code: String, scale: Int, unit: Char)
    private val Int.caption: String get() = "$code:${this * scale}$unit"

    context(prefix: String, width: Int, _: Long)
    var String.title: String
        get() = prefix + this.padStart(width)
        set(value) { require(value == prefix + this.padStart(width)) }
}

annotation class Segment(val path: String)

interface Destination<out T>

class Button : Destination<List<String.(Int) -> String>>
class Field : Destination<List<(String, Int) -> String>>

private annotation class Slot

@Target(AnnotationTarget.TYPE)
annotation class Hint(val text: String)

class Form {
    fun submit(
        @Slot caption: @Hint("caption") String.(Int) -> String,
        rows: List<@Hint("row") String.(Int) -> String>,
        @Suppress("REDUNDANT_PROJECTION") cells: List<out @Hint("cell") String>,
        plain: (String, Int) -> String = String::repeat,
        vararg extras: String,
    ): String = caption(rows.first().invoke(cells.first(), 1), 2) + plain("text", extras.size)
}

sealed class Section<K : CharSequence> : Destination<List<K?>> {
    @Segment("article")
    class Article : Section<String>()
    object Help : Section<String>()
    companion object Home
}
