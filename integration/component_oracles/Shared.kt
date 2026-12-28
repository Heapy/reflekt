package contract

import kotlin.reflect.KProperty1
import contract.peer.External

annotation class Note

class Descriptor {
    @field:Note val annotatedField: Int = 0
    @Note val annotated: Int = 0
    val small: Int = 1
    val isReady: Boolean = true
    val title: String = "value"
    var count: Long = 1L
    val lazyValue: String by lazy { "value" }
    private fun hidden() = 42
    fun self(value: Descriptor): Descriptor = value
    fun echo(value: Long) = value
    fun tiny(value: Byte) = value
    fun letter(value: Char) = value
    fun small(value: Short) = value
    fun near(value: Float) = value
    fun real(value: Double) = value
    @Note fun decorated(value: Int) = value
    fun items(value: Collection<Int>?) = value
    fun unique(value: Set<String>) = value
    fun pairs(value: Map<String, Int>) = value
    fun next(value: Iterator<Int>) = value
    fun position(value: ListIterator<String>) = value
    fun nullable(value: Int?): Int? = value
    fun block() {}
    fun <T> share(value: T): T = value
    fun <T: CharSequence> constrained(value: T): T = value
    fun list(value: List<String>): MutableList<String> = value.toMutableList()
    fun many(x: Int, y: Int): Int = x - y
    suspend fun paused(value: Int): Int = value
    fun String.lengthOf() = length
}

class Reads {
    val index: Int = 1
    val left: String = "a"
    val right: String = "b"
}
class Box<T>(val value: T)
private class Hidden(val value: Int)
class Nest {
    inner class Inner(val value: Int)
}
object Singleton { val value: Int = 2 }
@JvmInline value class Wrapped(val value: Int)

fun readNumber(key: KProperty1<Reads, Int>, target: Reads) = key.get(target)
fun readWord(key: KProperty1<Reads, String>, target: Reads) = key.get(target)
fun readExternal(key: KProperty1<External, Int>, target: External) = key.get(target)
fun readUnrelated(value: String) = value.trim()
