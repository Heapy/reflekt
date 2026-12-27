package stress

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.reflect.KFunction
import kotlin.reflect.full.callSuspend
import kotlin.reflect.full.callSuspendBy
import kotlinx.coroutines.*

class Handler {
    val defaults = AtomicInteger()
    val continuation = CompletableFuture<CancellableContinuation<Int>>()

    suspend fun handle(amount: Int = 7.also { defaults.incrementAndGet() }): Int =
        amount + suspendCancellableCoroutine<Int> { check(continuation.complete(it)) }
}

private suspend fun deliver(fn: KFunction<Int>, named: Boolean) =
    if (named) fn.callSuspendBy(emptyMap()) else fn.callSuspend(7)

private enum class Order { CANCEL, RESUME, RACE, DOUBLE }

private suspend fun ExecutorService.exercise(named: Boolean, order: Order) = supervisorScope {
    val handler = Handler()
    val exits = AtomicInteger()
    val completions = AtomicInteger()
    val job = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
        try {
            deliver(handler::handle, named)
        } finally {
            exits.incrementAndGet()
        }
    }
    job.invokeOnCompletion { completions.incrementAndGet() }
    val suspended = handler.continuation.get(10, SECONDS)
    check(!job.isCompleted)
    when (order) {
        Order.CANCEL -> {
            job.cancel()
            suspended.resume(35)
        }
        Order.RESUME -> {
            suspended.resume(35)
            job.cancel()
        }
        Order.RACE -> race(2) { actor, gate ->
            gate.await(10, SECONDS)
            if (actor == 0) job.cancel() else suspended.resume(35)
        }
        Order.DOUBLE -> {
            val failures = race(2) { _, gate ->
                gate.await(10, SECONDS)
                runCatching { suspended.resume(35) }.exceptionOrNull()
            }
            check(failures.filterNotNull().single() is IllegalStateException)
        }
    }
    val result = withTimeout(10_000) {
        job.join()
        runCatching { job.await() }
    }
    if (result.isSuccess) {
        check(result.getOrThrow() == 42 && order != Order.CANCEL)
    } else {
        check(result.exceptionOrNull() is CancellationException && job.isCancelled)
        check(order == Order.CANCEL || order == Order.RACE)
    }
    check(exits.get() == 1 && completions.get() == 1)
    check(handler.defaults.get() == if (named) 1 else 0)
}

fun ExecutorService.raceSuspensions() = runBlocking {
    for (named in listOf(false, true)) {
        exercise(named, Order.CANCEL)
        exercise(named, Order.RESUME)
        repeat(128) {
            exercise(named, Order.RACE)
            exercise(named, Order.DOUBLE)
        }
    }
    println("suspensions positional=258 named=258")
}
