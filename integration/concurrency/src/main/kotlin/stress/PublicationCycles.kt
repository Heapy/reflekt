package stress

import io.heapy.reflekt.index.Registry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray

private const val WORKERS = 3

private fun ExecutorService.cycle() {
    val gate = CyclicBarrier(WORKERS)
    val attempts = AtomicIntegerArray(WORKERS)
    val files = arrayOfNulls<Lazy<String>>(WORKERS)
    for (i in files.indices) {
        files[i] = lazy(LazyThreadSafetyMode.PUBLICATION) {
            if (attempts.incrementAndGet(i) == 1) {
                gate.await(10, SECONDS)
                val next = (i + 1) % WORKERS
                check(Registry.publish(files[next]!!) == "file$next")
            }
            "file$i"
        }
    }
    val jobs = files.mapIndexed { i, file ->
        submit<Throwable?> { runCatching { check(Registry.publish(file!!) == "file$i") }.exceptionOrNull() }
    }
    val failure = jobs.mapNotNull { it.get(15, SECONDS) }.single()
    check(failure is IllegalStateException && failure.message == "Recursive Reflekt initialization")
    check(files.indices.map(attempts::get).sorted() == listOf(1, 1, 2))
    for (i in files.indices) check(Registry.publish(files[i]!!) == "file$i")
}

private fun ExecutorService.retry() {
    val started = CountDownLatch(WORKERS)
    val failure = IllegalStateException("interrupted provider")
    val attempts = AtomicInteger()
    val file = lazy(LazyThreadSafetyMode.PUBLICATION) {
        check(started.await(10, SECONDS))
        if (attempts.incrementAndGet() == 1) throw failure
        Any()
    }
    val jobs = List(WORKERS) {
        submit<Result<Any>> {
            started.countDown()
            runCatching { Registry.publish(file) }
        }
    }
    val results = jobs.map { it.get(15, SECONDS) }
    check(results.mapNotNull { it.exceptionOrNull() }.single() === failure)
    val winner = Registry.publish(file)
    check(results.count { it.getOrNull() === winner } == WORKERS - 1 && attempts.get() == 2)
}

fun main() = withWorkers(WORKERS) {
    repeat(64) {
        cycle()
        retry()
    }
    println("publication cycles=64 retries=64")
}
