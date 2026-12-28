package perf

class Four(a: Int, b: Int, c: Int, d: Int) {
    val total = a + 2 * b + 3 * c + 4 * d
    fun default3(x: Int, y: Int, z: Int = 7) = total + 2 * x + 3 * y + 4 * z
    fun checked3(x: Int, y: Int, z: Int) = total + 2 * x + 3 * y + 4 * z
}

class Ten(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, i: Int, j: Int) {
    val total = a + 2 * b + 3 * c + 4 * d + 5 * e + 6 * f + 7 * g + 8 * h + 9 * i + 10 * j
}

internal class BodyRoute(private val shape: Int) {
    val target = Four(17, 0, 0, 0)
    val method = when (shape) {
        0 -> mirror(target.javaClass).constructors.single()
        1 -> mirror(Ten::class.java).constructors.single()
        2 -> mirror(target.javaClass).members.single { it.name == "default3" }
        3 -> mirror(target.javaClass).members.single { it.name == "checked3" }
        else -> error("Invalid body shape")
    }

    fun fresh(x: Int): Any? = when (shape) {
        0 -> method.call(x, x + 1, x + 2, x + 3)
        1 -> method.call(x, x + 1, x + 2, x + 3, x + 4, x + 5, x + 6, x + 7, x + 8, x + 9)
        else -> method.call(target, x + 1, x + 2, x + 3)
    }
}
