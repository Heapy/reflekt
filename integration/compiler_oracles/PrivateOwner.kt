package boundary

class Piece private constructor(val id: Int = 1) {
    constructor(label: String = "value") : this(label.length)

    private companion object Hidden
    private class Nested

    private val secret get() = id
    private val String.extension get() = length
    private fun String.shout() = uppercase()
    private fun concealed() = secret
    fun visible() = id
}

class Labels {
    val title = "label"
    private val String.caption get() = trim()
}

class Routes {
    fun route() = "default"
    private fun String.route() = uppercase()
}
