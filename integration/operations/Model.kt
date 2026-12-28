package specimen

annotation class Mark(val id: Int)

interface Base

@Mark(7)
class Sample(var value: Int = 17) : Base {
    companion object
    class Nested
    @Mark(9) fun plus(@Mark(13) delta: Int = 2) = value + delta
    fun String.append() = this + value
    var String.lengthPlus: Int
        get() = length + value
        set(next) { value = next - length }
    suspend fun delay(delta: Int) = value + delta
    context(label: String) fun labelled() = label + value
    val token by lazy { "ok" }
}

class Box<out T : CharSequence>(val el: T)

object Singleton : Base

fun source(value: Int) = value * 2

var counter = 20
