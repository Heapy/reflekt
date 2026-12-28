package boundary

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.jvm.functions.FunctionN
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties

private class Dispatcher : () -> Int, (Int) -> Int {
    override fun invoke() = -1
    override fun invoke(value: Int) = value + 1
}

private typealias Batch = (
    Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int, Int,
) -> Int

private class Listener(private val size: Int) : FunctionN<Int> {
    var queries = 0
    override val arity: Int get() {
        queries++
        return size
    }
    override fun invoke(vararg args: Any?) = args.sumOf { it as Int }
}

object Schedule {
    @JvmStatic fun enqueue(job: (Int) -> Int) = job(19)
}

class Handlers {
    var handle: (Int) -> Int = { 0 }
    fun run(job: ((Int) -> Int)?) = job?.invoke(4) ?: 3
    fun schedule(jobs: MutableList<(Int) -> Int>) = jobs.single()(6)
    fun batch(job: Batch) = job(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23)
    fun start(job: suspend () -> Int): Int {
        var result = -1
        job.startCoroutine(Continuation(EmptyCoroutineContext) { result = it.getOrThrow() })
        return result
    }
}

fun main() {
    val handler = Handlers()
    val both = Dispatcher()
    val property = Handlers::class.declaredMemberProperties.single() as KMutableProperty1<Handlers, Any?>
    property.set(handler, both)
    val jobs = Handlers::class.declaredMemberFunctions.associateBy { it.name }
    fun call(name: String, arg: Any?) = (jobs.getValue(name) as Function2<Handlers, Any?, *>)(handler, arg)
    val ordinary: (Continuation<Int>) -> Any? = { 11 }
    val results = listOf(
        handler.handle(2), call("run", both), jobs.getValue("run").call(handler, null),
        call("schedule", buildList<(Int) -> Int> { add(both) }), call("start", ordinary),
    )
    val listener = Listener(23)
    val sum = call("batch", listener)
    val other = Listener(1)
    val mismatch = try {
        call("run", other)
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    val enqueue = Schedule::class.declaredMemberFunctions.single() as Function2<Any?, Any?, *>
    val sent = enqueue(Schedule, both)
    val missingOwner = try {
        enqueue(null, both)
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    println("handlers.callbacks|$results|$sum|${listener.queries}|${other.queries}|$mismatch|$sent|$missingOwner")
}
