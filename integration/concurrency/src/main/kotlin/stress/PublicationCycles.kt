package stress

import io.heapy.reflekt.index.Registry
import org.openjdk.jcstress.infra.results.II_Result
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

// Force both legal schedules independently of how often the free-running JCStress actors overlap.
private fun ExecutorService.ordered(
    name: String, publish: () -> Unit, observe: (II_Result) -> Unit, after: (II_Result) -> Unit, publishFirst: Boolean,
) {
    val result = II_Result()
    val read = { observe(result) }
    val actions = if (publishFirst) listOf(publish, read) else listOf(read, publish)
    for (action in actions) submit { action() }.get(10, SECONDS)
    after(result)
    println("ordered $name ${result.r1}, ${result.r2}")
}

fun main() = withWorkers(WORKERS) {
    for (first in listOf(false, true)) {
        val grant = AccessVisibility()
        ordered("AccessVisibility", grant::grant, grant::observe, grant::after, first)
        val cache = CachePublication()
        ordered("CachePublication", cache::publish, cache::observe, cache::after, first)
    }
    repeat(64) {
        cycle()
        retry()
    }
    println("publication cycles=64 retries=64")
}
