import kotlin.reflect.KClass

annotation class Leaf(val n: Int)
annotation class Label(
    val ints: IntArray,
    val words: Array<String>,
    val nested: Array<Leaf>,
    val types: Array<KClass<*>>,
)

@Label([1], ["a"], [Leaf(2)], [String::class])
class Owner

fun main() {
    val input = intArrayOf(1)
    val direct = Label(input, arrayOf("a"), arrayOf(Leaf(2)), arrayOf(String::class))
    val loaded = Owner::class.java.getDeclaredAnnotation(Label::class.java)
    for ((name, value) in listOf("declared" to loaded, "constructed" to direct)) {
        val hash = value.hashCode()
        value.ints[0] = 4
        value.words[0] = "b"
        value.nested[0] = Leaf(3)
        value.types[0] = Long::class
        val row = listOf(value.ints[0], value.words[0], value.nested[0].n, value.types[0].java)
        val expected = if (value === direct) listOf(4, "b", 3, String::class.java) else listOf(1, "a", 2, String::class.java)
        check(row == expected && (hash != value.hashCode()) == (value === direct))
        println("$name $row hashChanged=${hash != value.hashCode()}")
    }
    check(input.single() == 4)
    println("input=${input.single()}")
}
