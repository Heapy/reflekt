package io.heapy.reflekt

import java.lang.management.ManagementFactory
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS

/** Detect waiting for the caller's monitor directly. The deadline only guards unrelated stalls. */
internal fun <T> whileMonitorHeld(monitor: Any, seconds: Long, operation: () -> T): T {
    val result = FutureTask(operation)
    val worker = Thread(result).apply { isDaemon = true }
    val threads = ManagementFactory.getThreadMXBean()
    synchronized(monitor) {
        worker.start()
        val deadline = System.nanoTime() + SECONDS.toNanos(seconds)
        while (!result.isDone && System.nanoTime() < deadline) {
            if (worker.state == Thread.State.BLOCKED) {
                val blocked = threads.getThreadInfo(worker.id)
                if (blocked?.lockOwnerId == Thread.currentThread().id &&
                    blocked.lockInfo?.identityHashCode == System.identityHashCode(monitor)) {
                    throw AssertionError("Lookup waited for the occupied ${monitor.javaClass.name} monitor")
                }
            }
            Thread.sleep(1)
        }
        check(result.isDone) { "Lookup did not finish under the occupied monitor" }
    }
    return result.get()
}
