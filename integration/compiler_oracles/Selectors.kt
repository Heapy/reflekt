package boundary

class Choice {
    fun left() = 1
    fun right() = 2
}

private val visits = mutableListOf<String>()

// A one-argument call on a member name is not necessarily a simple equality.
private fun String.means(alias: String): Boolean {
    if (this == "left" || this == "right") visits += this
    return this == "left" && alias == "right"
}

fun main() {
    val type = Choice::class
    val pick = type.members.single { it.name.means("right") }
    val other = type.members.single { it.name == "left" }
    val captured = try {
        type.members.single { other.name == "right" }.name
    } catch (missing: NoSuchElementException) {
        "no match"
    }
    println("selector.name|${pick.name}|${pick.call(Choice())}|${visits.sorted()}|$captured")
}
