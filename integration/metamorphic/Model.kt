open class Base {
    fun inherited() = 3
}

open class Middle : Base()

class Subject(val number: Int) : Middle() {
    fun combine(label: String?, weight: Int) = label.toString() + ":" + (number + weight)
    fun plus(delta: Int = 7) = number + delta
    fun traced(delta: Int) = step("body", number + delta)
    suspend fun later(delta: Int): Int {
        pause()
        return number + delta
    }
}

class Slot(var value: String?)

interface Source<out T>
interface Sink<in T>

fun badReceiver(): Subject = reject("receiver")
fun badArgument(): Int = reject("argument")
