package golden

import io.heapy.reflekt.Reflekt
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.memberProperties
import kotlinx.reflect.lite.jvm.kotlin as asLite

class Target(val number: Int) {
    fun plus(delta: Int = 7) = number + delta
}

class Empty
class Generic<T>(val entry: T)

fun literalFlag() = Target::class.isFinal
fun liteFlag() = Target::class.java.asLite.isFinal
fun literalProperty(index: Int) = Target::class.memberProperties.elementAt(index).name
fun construct() = Empty::class.createInstance()
fun factory() = Reflekt.constructor<Target, (Int) -> Target>()
fun literalMember() = Target::class.members.single { it.name == "plus" }

fun main() {
    check(literalFlag() && liteFlag())
    check(literalProperty(0) == "number")
    check(construct().javaClass == Empty::class.java)
    check(factory()(8).number == 8)
    check(literalMember().name == "plus")
    check(Generic("valid").entry == "valid")
    println("Static verification passed")
}
