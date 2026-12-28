package perf

// Every position contributes to the result. The Java driver keeps returns inside Integer.valueOf's cache.
class BorrowedTarget(private val seed: Int) {
    fun arity0() = seed
    fun arity1(a: Int) = seed + a
    fun arity2(a: Int, b: Int) = seed + a + 2 * b
    fun arity3(a: Int, b: Int, c: Int) = seed + a + 2 * b + 3 * c
    fun arity4(a: Int, b: Int, c: Int, d: Int) = seed + a + 2 * b + 3 * c + 4 * d
    fun arity5(a: Int, b: Int, c: Int, d: Int, e: Int) = seed + a + 2 * b + 3 * c + 4 * d + 5 * e
    fun arity6(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int) = seed + a + 2 * b + 3 * c + 4 * d + 5 * e + 6 * f
    fun arity7(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int) =
        seed + a + 2 * b + 3 * c + 4 * d + 5 * e + 6 * f + 7 * g
    fun arity8(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int) =
        seed + a + 2 * b + 3 * c + 4 * d + 5 * e + 6 * f + 7 * g + 8 * h
    fun arity9(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, i: Int) =
        seed + a + 2 * b + 3 * c + 4 * d + 5 * e + 6 * f + 7 * g + 8 * h + 9 * i
    fun arity10(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, i: Int, j: Int) =
        seed + a + 2 * b + 3 * c + 4 * d + 5 * e + 6 * f + 7 * g + 8 * h + 9 * i + 10 * j

    // Two extra values put the special slot beyond the three JVM arguments including the receiver.
    fun <T : CharSequence> bounded(value: T) = seed + value.length
    fun <T : CharSequence> boundedMore(a: Int, b: Int, value: T) = seed + a + 2 * b + value.length

    fun <T : Int?> nullable(value: T) = seed + (value ?: 3)
    fun <T : Int?> nullableMore(a: Int, b: Int, value: T) = seed + a + 2 * b + (value ?: 3)

    fun widen(value: Long) = seed + value.toInt()
    fun widenMore(a: Int, b: Int, value: Long) = seed + a + 2 * b + value.toInt()

    fun <T : CharSequence> vararg(vararg values: T) = seed + values[0].length + 2 * values[1].length
    fun <T : CharSequence> varargMore(a: Int, b: Int, vararg values: T) =
        seed + a + 2 * b + values[0].length + 2 * values[1].length
}
