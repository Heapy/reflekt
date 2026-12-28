package boundary

class Record(val key: String) {
    private val secret get() = key.reversed()
    private val String.cell get() = this + key
    fun read() = key
}

class Handler {
    val label = "demo"
    private inline fun <reified T> accepts(value: Any) = value is T
    private fun submit() = label
    private fun String.route() = this + label
}

class Plain private constructor(val value: Int = 0)
