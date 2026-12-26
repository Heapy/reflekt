package minimal

fun increment(value: Int): Int = value + 1

internal class Unindexed(val size: Int) {
    fun doubled() = 2 * size
}
