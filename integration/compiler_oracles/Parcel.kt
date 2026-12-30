package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.KFunction
import kotlin.reflect.KProperty1

object Terminal
class Parcel(val label: String)

fun main() {
    val parcel = Parcel("rush")
    val queue = Terminal::class.objectInstance === Terminal
    val absent = Parcel::class.objectInstance == null
    val read: KProperty1.Getter<Parcel, String> = Parcel::label.getter
    val function: KFunction<String> = read
    val callable: KCallable<String> = function
    val first = read.call(parcel)
    val second = function.call(parcel)
    val third = callable.call(parcel)
    val direct = parcel.label
    println("parcel|$queue|$absent|$first|$second|$third|$direct")
}
