package cases

import kotlin.reflect.full.createInstance

private val order = mutableListOf<String>()

private fun broken(): String {
    order += "default"
    throw IllegalStateException("constructor default")
}

class FailedDefault(val n: String = broken()) {
    init { order += "unreachable" }
}

class FailedBody {
    init {
        order += "body"
        throw IllegalArgumentException("constructor body")
    }
}

class WorkingDefault(val label: String = "value".also { order += it })

fun compareDirectConstruction() {
    order.clear()
    fun failure(block: () -> Any) = generateSequence(runCatching(block).exceptionOrNull()) { it.cause }
        .map { it.javaClass.simpleName }.toList()
    val fromDefault = failure { FailedDefault::class.createInstance() }
    val fromBody = failure { FailedBody::class.createInstance() }
    val value = WorkingDefault::class.createInstance().label
    println("case createInstance " + listOf(fromDefault, fromBody, value, order))
}
