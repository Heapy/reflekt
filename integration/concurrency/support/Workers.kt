package stress

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

fun withWorkers(count: Int, action: ExecutorService.() -> Unit) {
    val workers = Executors.newFixedThreadPool(count) { Thread(it).apply { isDaemon = true } }
    try {
        workers.action()
    } catch (failure: Throwable) {
        // A Future or barrier can time out before the launcher needs to run jcmd.
        for ((thread, frames) in Thread.getAllStackTraces()) {
            System.err.println("${thread.name} ${thread.state}")
            frames.forEach { System.err.println("    at $it") }
        }
        throw failure
    } finally {
        workers.shutdownNow()
    }
}
