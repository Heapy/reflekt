package boundary

class Sentinel
annotation class Leaf(val label: String = "fresh")
annotation class Box(val nested: Leaf = Leaf())
annotation class Bundle(val parts: Array<Box> = [Box(), Box(), Box()])
annotation class Space(val name: String)
annotation class Symbol(val symbol: Char)
annotation class Bounds(
    val bytes: Byte = -1,
    val ratio: Float = Float.POSITIVE_INFINITY,
    val small: Double = Double.NEGATIVE_INFINITY,
    val invalid: Double = Double.NaN,
    val text: String = "quote\"",
)

@Space("line\n")
@Symbol('\t')
@Bounds
@Bundle
class Shape

private inline fun <reified T : Annotation> selected(): T =
    Shape::class.annotations.filterIsInstance<T>().single()

fun main() {
    val space = selected<Space>().toString()
    val symbol = selected<Symbol>().toString()
    val bounds = selected<Bounds>().toString()
    // Member iteration order for a JVM annotation is unspecified.
    val entries = listOf("bytes=(byte)0xff", "ratio=1.0f/0.0f", "small=-1.0/0.0", "invalid=0.0/0.0", "text=\"quote\\\"\"")
    val missing = entries.filterNot { it in bounds }
    val bundle = selected<Bundle>()
    val copy = bundle.parts
    copy[0] = Box(Leaf("changed"))
    val values = bundle.parts.map { it.nested.label }
    println("annotation.spelling|$space|$symbol|$missing|$values")
}
