package boundary

import java.util.concurrent.Callable
import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.superclasses

class Runner : Runnable, Callable<Int> {
    var count = 0
    override fun call() = ++count
    override fun run() { count++ }
}

fun main() {
    val value = Runner()
    val members = Runner::class.memberFunctions.filter { it.name == "run" || it.name == "call" }.associateBy { it.name }
    members.getValue("run").call(value)
    val next = members.getValue("call").call(value)
    val parents = Runner::class.superclasses.map { it.simpleName }.sortedBy { it }
    val ancestry = Runner::class.allSupertypes.map { it.arguments.size }.sorted()
    val empty = try {
        java.lang.StringBuilder::class.createInstance().length.toString()
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    println("java.owners|$parents|$ancestry|${members.keys.sorted()}|$next:${value.count}|$empty")
}
