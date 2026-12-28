package frozen

import api.OrderBase
import api.OrderPort
import kotlin.reflect.full.memberFunctions

abstract class OrderChild : OrderBase(), OrderPort

fun main(args: Array<String>) {
    repeat(args.single().toInt()) { System.identityHashCode(Any()) }
    println(OrderChild::class.memberFunctions.filter { it.name == "read" }.map { it.visibility })
}
