package stress

import java.lang.ref.Reference
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.NANOSECONDS

/** One cohort, with no strong reference to any of its members. */
class Pending<T : Any>(private val kind: String, private val queue: ReferenceQueue<T> = ReferenceQueue()) {
    private val references = ArrayList<WeakReference<T>>()
    private var cleared = 0

    fun track(value: T) = WeakReference(value, queue).also { references += it }

    fun isLive(index: Int) = references[index].get() != null

    fun await(): Int {
        check(references.isNotEmpty())
        val pressure = arrayOfNulls<ByteArray>(8)
        for (i in 0 until 256) {
            while (queue.poll() != null) cleared++
            if (cleared == references.size) break
            pressure[i % pressure.size] = ByteArray(256 * 1024)
            if (i % pressure.size == pressure.lastIndex) {
                System.gc()
                // A weak reference can clear before the JVM places it on the queue.
                val deadline = System.nanoTime() + MILLISECONDS.toNanos(50)
                while (cleared < references.size) {
                    val remaining = NANOSECONDS.toMillis(deadline - System.nanoTime())
                    if (remaining <= 0 || queue.remove(remaining) == null) break
                    cleared++
                }
            }
        }
        while (queue.poll() != null) cleared++
        val live = references.count { it.get() != null }
        check(live == 0 && cleared == references.size) {
            "retention $kind live=$live enqueued=$cleared expected=" + references.size
        }
        Reference.reachabilityFence(pressure)
        Reference.reachabilityFence(references)
        return cleared
    }
}
