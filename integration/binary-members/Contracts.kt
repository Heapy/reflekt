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
