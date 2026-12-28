package kotlinx.reflect.lite.foreign

class Foreign {
    fun `|`(): Int = 1
    fun `%`(): Int = 2
    fun `,`(): Int = 4
    fun été(): Int = 8
}

fun main() {
    val source = Foreign()
    println("diagnostic.values|" + (source.`|`() + source.`%`() + source.`,`() + source.été()))
}
