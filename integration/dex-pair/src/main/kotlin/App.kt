package dexsample

class Calculator(private val initial: Int) {
    fun add(amount: Int): Int = initial + amount
    fun subtract(amount: Int): Int = initial - amount
}

private fun dispatch(initial: Int, method: String): Any? {
    val target = Calculator::class.constructors.single().call(initial)
    val operation = when (method) {
        "add" -> Calculator::class.members.single { it.name == "add" }
        "subtract" -> Calculator::class.members.single { it.name == "subtract" }
        else -> error("Unknown operation $method")
    }
    return operation.call(target, 7)
}

fun main(args: Array<String>) {
    println("DEX result ${dispatch(args[0].toInt(), args[1])}")
}
