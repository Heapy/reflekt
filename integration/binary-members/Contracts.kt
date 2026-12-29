package shared

interface Contract {
    fun make(): Any
    val token: Any
}
open class Base : Contract {
    @Mark("specific") override fun make() = "result"
    @Mark("specific") override val token: String get() = "value"
}
interface Narrow {
    fun make(): String
    val token: String
}
interface Codec {
    fun <T> encode(value: T): Any
    fun <T : Comparable<T>> render(value: List<T?>): Any
    fun <T : CharSequence> encode(value: T, salt: Int): Any
}
open class CodecBase : Codec {
    override fun <R> encode(value: R): String = "base:$value"
    override fun <T : Comparable<T>> render(value: List<T?>) = value.joinToString()
    override fun <U : CharSequence> encode(value: U, salt: Int) = "$value-$salt"
}

interface Captured<A> {
    fun <T : Comparable<T>> pair(input: Pair<A, T?>): Any
}
interface ByNumber {
    fun <T : Number> accept(value: T): Any
}
interface ByText {
    fun <T : CharSequence> accept(value: T): String
}

open class ContextParent {
    var saved = 0

    context(n: Int)
    open val code: Int get() = n + 1

    context(n: Int)
    var entry: Int
        get() = saved + n
        set(value) { saved = value - n }
}

open class ForwardBounds {
    fun <T : Comparable<Array<U>>, U : Number> run(value: T) = value
}
open class RecursiveBounds {
    fun <T : Comparable<Array<T>>> run(value: T) = value
}
open class NestedBounds<C> {
    fun <T : Comparable<Array<Array<out U?>>>, U : V, V : C> run(value: T) = value
}
open class MutualBounds {
    fun <T : Comparable<Array<U>>, U : Comparable<Array<T>>> run(value: T) = value
}

open class ArrayBase<T> {
    fun echo(values: Array<T>) = values
    fun nested(values: Array<Array<T>>) = values
    fun wide(a: Int, b: Int, vararg values: T) = a + b + values.size
}

interface IntersectionContract<T> {
    val label: String
    val projected: T
    fun plus(arg: Int): Int
    infix operator fun minus(arg: Int): Number
    fun applyAll(block: () -> Int): Int
    fun nativeCall(): Int
}

interface GeneralResult {
    fun read(): CharSequence
    val data: CharSequence
}
interface VariableResult<T : CharSequence> {
    fun read(): T
    val data: T
}
interface TextResult {
    fun read(): String
    val data: String
}
interface BottomResult {
    fun read(): Nothing
    val data: Nothing
}
interface OptionalTextResult {
    fun read(): String?
    val data: String?
}
interface OptionalBottomResult {
    fun read(): Nothing?
    val data: Nothing?
}
