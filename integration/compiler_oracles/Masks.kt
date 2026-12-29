package boundary

import external.Remote
import kotlin.reflect.full.callSuspendBy

open class Arguments {
    open suspend fun compute(
        a0: Int = 1, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int,
        a8: Int, a9: Int, a10: Int, a11: Int, a12: Int, a13: Int, a14: Int, a15: Int,
        a16: Int, a17: Int, a18: Int, a19: Int, a20: Int, a21: Int, a22: Int, a23: Int,
        a24: Int, a25: Int, a26: Int, a27: Int, a28: Int, a29: Int, a30: Int, a31: Int = a0 + a30,
    ) = a0 + a15 + a31

    context(seed: Int)
    suspend fun String.adjust(
        a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, a7: Int, a8: Int,
        a9: Int, a10: Int, a11: Int, a12: Int, a13: Int, a14: Int, a15: Int, a16: Int,
        a17: Int, a18: Int, a19: Int, a20: Int, a21: Int, a22: Int, a23: Int, a24: Int,
        a25: Int, a26: Int, a27: Int, a28: Int, a29: Int, a30: Int, a31: Int = seed + a30,
    ) = length + a31
}

class Derived : Arguments()
class Client : Remote()

private suspend fun atBoundary(receiver: Derived, oracle: Boolean): String {
    val method = Derived::class.members.single { it.name == "adjust" }
    val input = method.parameters.dropLast(1).associateWith {
        when (it.index) {
            0 -> receiver
            1 -> 5
            2 -> "row"
            else -> it.index - 2
        }
    }
    if (!oracle) return "${method.callBy(input)}/${method.callSuspendBy(input)}"
    check(method.callSuspendBy(input + (method.parameters.last() to 10)) == 13)
    val direct = with(receiver) {
        with(5) {
            "row".adjust(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20,
                         21, 22, 23, 24, 25, 26, 27, 28, 29, 30)
        }
    }
    return "$direct/$direct"
}

private suspend fun beyondBoundary(): Any? {
    val receiver = Client()
    val method = Client::class.members.single { it.name == "combine" }
    val input = method.parameters.dropLast(1).associateWith { if (it.index == 0) receiver else it.index }
    return method.callSuspendBy(input)
}

suspend fun main(args: Array<String>) {
    val receiver = Derived()
    val method = Derived::class.members.single { it.name == "compute" }
    val arguments = method.parameters.filterNot { it.isOptional }.associateWith {
        if (it.index == 0) receiver else it.index - 1
    }
    val results = if (args.single() == "oracle") {
        // Full rejects omitted arguments at this suspend arity. Check its complete
        // invocation separately and use ordinary Kotlin for both omissions.
        val supplied = arguments + mapOf(method.parameters[1] to 5, method.parameters[32] to 35)
        val defaults = receiver.compute(
            a1 = 1, a2 = 2, a3 = 3, a4 = 4, a5 = 5, a6 = 6, a7 = 7, a8 = 8, a9 = 9, a10 = 10,
            a11 = 11, a12 = 12, a13 = 13, a14 = 14, a15 = 15, a16 = 16, a17 = 17, a18 = 18, a19 = 19, a20 = 20,
            a21 = 21, a22 = 22, a23 = 23, a24 = 24, a25 = 25, a26 = 26, a27 = 27, a28 = 28, a29 = 29, a30 = 30,
        )
        val explicit = receiver.compute(5, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20,
                                        21, 22, 23, 24, 25, 26, 27, 28, 29, 30)
        check(method.callSuspendBy(supplied) == explicit)
        defaults to explicit
    } else {
        method.callSuspendBy(arguments) to method.callSuspendBy(arguments + (method.parameters[1] to 5))
    }
    val boundary = atBoundary(receiver, args.single() == "oracle")
    println("mask.inherited|${arguments.size}|${results.first}|${results.second}|$boundary|${beyondBoundary()}")
}
