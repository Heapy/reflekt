package boundary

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
