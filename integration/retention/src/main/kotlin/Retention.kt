package stress

import com.sun.management.HotSpotDiagnosticMXBean
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.ref.Reference
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.net.URL

class BoundTarget(val id: String) {
    fun render(value: String, suffix: String = "!") = id + value + suffix
}

private const val BATCH = 4096
private var retained: Any? = null

// Model a reference handler delivering one cleared entry just after each empty poll.
internal fun staggeredDelivery() {
    val waiting = ArrayDeque<WeakReference<Any>>()
    val queue = object : ReferenceQueue<Any>() {
        override fun remove(timeout: Long): Reference<out Any>? {
            check(waiting.removeFirst().enqueue())
            return super.remove(timeout)
        }
    }
    val pending = Pending("staggered", queue)
    repeat(64) {
        val weak = pending.track(queue)
        weak.clear()
        waiting.addLast(weak)
    }
    pending.await()
    check(waiting.isEmpty())
}

private fun boundBatch(offset: Int, count: Int, leak: Boolean = false): Pending<BoundTarget> {
    val pending = Pending<BoundTarget>("receiver")
    repeat(count) { i ->
        val id = "r" + (offset + i)
        val owner = BoundTarget(id)
        pending.track(owner)
        val key = owner::render.parameters.first()
        val handle = owner::render
        check(handle.callBy(mapOf(key to "x")) == id + "x!")
        if (leak && i == 0) retained = handle
    }
    return pending
}

private fun loaderBatch(
    jar: URL, count: Int, control: String? = null, owners: Pending<Class<*>>? = null,
): Pending<ClassLoader> {
    val pending = Pending<ClassLoader>(control ?: "loader")
    repeat(count) { i ->
        child(jar).use { loader ->
            pending.track(loader)
            val entry = inspect(loader, "owner$i", i % 2 == 0)
            owners?.track(entry.type.java)
            if (control != null && i == 0) retained = if (control == "lite") retainLiteView(entry.type) else entry
        }
    }
    return pending
}

private fun control(kind: String, pending: Pending<*>) {
    try {
        pending.await()
    } catch (failure: IllegalStateException) {
        // Prove the selected reference alone accounts for the failure, then release it.
        check(retained != null && pending.isLive(0))
        retained = null
        val reclaimed = pending.await()
        println("control $kind retainedIndex=0 reclaimed=$reclaimed")
        throw failure
    }
}

private fun exercise(jar: URL) {
    val active = BoundTarget("control").let { WeakReference(it) to it::render }
    val loaded = child(jar).use { WeakReference(it) to inspect(it, "control", false).type }
    val memory = ManagementFactory.getMemoryMXBean()
    val loading = ManagementFactory.getClassLoadingMXBean()
    val baseline = loading.unloadedClassCount
    var receivers = 0
    var loaders = 0
    var owners = 0
    repeat(20) { window ->
        val limit = receivers + 50_000
        while (receivers < limit) {
            val count = minOf(BATCH, limit - receivers)
            val reclaimed = boundBatch(receivers, count).await()
            check(reclaimed == count)
            receivers += reclaimed
        }
        val payload = Pending<Class<*>>("payload")
        loaders += loaderBatch(jar, 50, owners = payload).await()
        owners += payload.await()
        System.gc()
        val used = memory.heapMemoryUsage.used
        check(active.first.get() != null && loaded.first.get() != null)
        val unloaded = loading.unloadedClassCount - baseline
        println("window ${window + 1} receivers=$receivers loaders=$loaders owners=$owners unloaded=$unloaded heap=$used")
    }
    Reference.reachabilityFence(active.second)
    Reference.reachabilityFence(loaded.second)
    println("retention passed")
}

fun main(args: Array<String>) {
    val jar = File(args[0]).toURI().toURL()
    try {
        when (args.getOrNull(1)) {
            null -> {
                staggeredDelivery()
                exercise(jar)
            }
            "receiver" -> control("receiver", boundBatch(0, BATCH, leak = true))
            "loader", "lite" -> control(args[1], loaderBatch(jar, 8, args[1]))
            else -> error("Unknown retention control")
        }
    } finally {
        if (java.lang.Boolean.getBoolean("reflekt.dumpHeap")) {
            ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)
                .dumpHeap(File("heap.hprof").absolutePath, true)
        }
        Reference.reachabilityFence(retained)
    }
}
