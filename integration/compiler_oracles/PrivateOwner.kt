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
