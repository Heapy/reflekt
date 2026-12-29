package boundary

import kotlin.jvm.functions.FunctionN
import kotlin.reflect.full.declaredMemberFunctions

private val events = mutableListOf<String>()

// A listener can implement both interfaces. Only the variable-arity call needs its arity.
private class Worker : (Int) -> Int, FunctionN<Int> {
    override val arity: Int get() {
        events += "arity"
        return 1
    }
    override fun invoke(value: Int): Int {
        events += "work"
        return value + 1
    }
    override fun invoke(vararg args: Any?): Int {
        events += "batch"
        return 1
    }
}

class WorkQueue {
    fun enqueue(job: (Int) -> Int): Int {
        events += "enqueue"
        return job(10)
    }
}

@Suppress("UNCHECKED_CAST")
fun main() {
    val queue = WorkQueue()
    val job = Worker()
    val operation = WorkQueue::class.declaredMemberFunctions.single()
    val handle = operation as Function2<WorkQueue, Any?, *>
    val direct = handle(queue, job)
    val observed = operation.call(queue, job)
    println("jobs.routing|$direct|$observed|$events")
}
