package boundary

import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.typeOf

fun main() {
    val function = Packet::class.declaredMemberFunctions.single()
    val values = function.parameters.drop(1).dropLast(1)
    val types = values.map { it.type.arguments.map { p -> p.type } }
    val shape = types.all { it.size == 64 && it.withIndex().all { (i, type) ->
        type == if (i % 2 == 0) typeOf<Array<Int>>() else typeOf<Array<String?>>()
    } }
    val parameter = function.parameters.last().type.classifier == function.typeParameters.single()
    val args = listOf(Packet()) + List(values.size) { Shape() } + "done"
    println("packet.shape|${values.size}|$shape|$parameter|${function.call(*args.toTypedArray())}")
}

class Packet {
    fun <T> read(p0: Shape, p1: Shape, p2: Shape, p3: Shape, p4: Shape, p5: Shape, p6: Shape, p7: Shape, marker: T) =
        "${listOf(p0, p1, p2, p3, p4, p5, p6, p7).distinct().size}:$marker"
}
