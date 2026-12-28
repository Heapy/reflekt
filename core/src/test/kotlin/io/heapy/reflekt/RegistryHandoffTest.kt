package io.heapy.reflekt

import io.heapy.reflekt.index.Registry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.concurrent.thread
import kotlin.test.*

internal const val PUBLICATION_CLASS = "io.heapy.reflekt.index.Publication"

/** Keep a broken claim isolated from the test process's global registry. */
class LockProbe : Runnable {
    override fun run() {
        val field = Class.forName(PUBLICATION_CLASS, true, javaClass.classLoader).getDeclaredField("owners")
        check(field.trySetAccessible())
        val lock = field.get(Registry)
        val token = Any()
        Registry.serialize(token) {
            assertFalse(Thread.holdsLock(lock))
            assertFailsWith<IllegalStateException> { Registry.serialize(token) { fail("unexpected reentry") } }
            assertFalse(Thread.holdsLock(lock))
        }
        assertFalse(Thread.holdsLock(lock))
        val failure = IllegalArgumentException("bad contributor")
        assertSame(failure, assertFailsWith<IllegalArgumentException> {
            Registry.serialize(token) {
                assertFalse(Thread.holdsLock(lock))
                throw failure
            }
        })
        assertFalse(Thread.holdsLock(lock))
        assertTrue(assertIs<Map<*, *>>(lock).isEmpty())
    }
}

/** Exercise first contention without resolving the signal through test introspection first. */
class FirstContentionProbe : Runnable {
    override fun run() {
        val token = Any()
        val flag = { Thread.currentThread().isInterrupted }
        val result = FutureTask {
            Thread.currentThread().interrupt()
            Registry.serialize(token, flag)
        }
        val waiter = object : Thread(result) {
            override fun interrupt() {
                assertFalse(holdsLock(javaClass.classLoader), "Interrupt callback inside class loading")
                super.interrupt()
            }
        }
        val signal = Registry.serialize(token) {
            waiter.isDaemon = true
            waiter.start()
            val deadline = System.nanoTime() + SECONDS.toNanos(5)
            while (!result.isDone && System.nanoTime() < deadline) {
                if (waiter.state == Thread.State.WAITING && !waiter.isInterrupted) {
                    val pending = synchronized(table("owners")) { table("waiting")[waiter] }
                    if (pending != null) return@serialize assertIs<CountDownLatch>(pending)
                }
                Thread.yield()
            }
            if (result.isDone) result.get()
            fail("Contender never waited for the owner")
        }
        if (signal.count != 0L) {
            signal.countDown()
            fail("Released publication did not wake its contender")
        }
        assertTrue(result.get(5, SECONDS))
    }

    private fun table(name: String): Map<*, *> {
        val field = Class.forName(PUBLICATION_CLASS, true, javaClass.classLoader).getDeclaredField(name)
        check(field.trySetAccessible())
        return assertIs<Map<*, *>>(field.get(null))
    }
}

private fun registryField(name: String): Any = Class.forName(PUBLICATION_CLASS).getDeclaredField(name).also {
    check(it.trySetAccessible())
}.get(Registry)

private val publicationMonitor = assertIs<Map<*, *>>(registryField("owners"))

internal fun assertPublicationUnlocked() {
    assertFalse(Thread.holdsLock(publicationMonitor), "The publication lock escaped its critical section")
    assertNoAbandonedClaims()
}

internal inline fun <T> checkedPublication(action: () -> T): T = try {
    action()
} finally {
    assertPublicationUnlocked()
}

// The owner removes its claim before waking waiters outside the monitor. Inspect a detached
// signal only after that owner's action returns or its thread terminates.
private fun assertNoAbandonedClaims() {
    val stranded = synchronized(publicationMonitor) {
        val waiting = assertIs<Map<*, *>>(registryField("waiting"))
        if (waiting.isEmpty()) return
        val contested = assertIs<Map<*, *>>(registryField("contested"))
        waiting.values.firstNotNullOfOrNull { value ->
            val signal = assertIs<CountDownLatch>(value)
            val field = signal.javaClass.getDeclaredField("owner")
            check(field.trySetAccessible())
            val owner = assertIs<Thread>(field.get(signal))
            val finished = owner === Thread.currentThread() || owner.state == Thread.State.TERMINATED
            val active = contested.any { (token, latch) -> latch === signal && publicationMonitor[token] === owner }
            signal.takeIf { finished && !active && signal.count > 0 }
        }
    } ?: return
    stranded.countDown()
    fail("A claimant stayed parked after the owner released its publication")
}

internal fun <T> Future<T>.awaitPublication(seconds: Long): T {
    val deadline = System.nanoTime() + SECONDS.toNanos(seconds)
    val poll = MILLISECONDS.toNanos(25)
    while (true) {
        val remaining = deadline - System.nanoTime()
        if (remaining <= poll) return get(remaining.coerceAtLeast(0), NANOSECONDS)
        try {
            return get(poll, NANOSECONDS)
        } catch (_: TimeoutException) {
            assertNoAbandonedClaims()
        }
    }
}

class RegistryHandoffTest {
    private class Request<T>(operation: () -> T) {
        init { assertPublicationUnlocked() }
        private val result = FutureTask { runCatching { checkedPublication(operation) } }
        private val worker = thread(isDaemon = true) { result.run() }

        fun awaitParked() {
            val deadline = System.nanoTime() + SECONDS.toNanos(5)
            while (!result.isDone && System.nanoTime() < deadline) {
                if (worker.state == Thread.State.WAITING) return
                Thread.sleep(1)
            }
            fail("Contender never parked behind the file owner")
        }

        fun finish() = result.awaitPublication(5)
    }

    @Test fun allContendersObserveTheWinnersValueAfterSuccess() = handoff(failOwner = false)

    @Test fun failedOwnerWakesAllContendersForOneSuccessfulRetry() = handoff(failOwner = true)

    @Test fun noPublicationLockEscapesIntoProviderCodeOrItsCaller() {
        val name = LockProbe::class.java.name
        val loader = object : ScopeClasses(javaClass.classLoader, name, Registry::class.java.name, PUBLICATION_CLASS) {
            var monitor: Any? = null
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                monitor?.let { assertFalse(Thread.holdsLock(it), "Application class loader resolving $name under lock") }
                return super.loadClass(name, resolve)
            }
        }
        val field = loader.loadClass(PUBLICATION_CLASS).getDeclaredField("owners")
        check(field.trySetAccessible())
        loader.monitor = field.get(null)
        val probe = loader.loadClass(name).getConstructor().newInstance() as Runnable
        probe.run()
    }

    @Test fun firstContenderNeverLinksItsSignalUnderAnInterruptHook() {
        val name = FirstContentionProbe::class.java.name
        val loader = object : ScopeClasses(javaClass.classLoader, name, Registry::class.java.name, PUBLICATION_CLASS) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                // JDK 17 and 21 Resource.getBytes can reassert an interrupt under this lock.
                val caller = Thread.currentThread()
                if (name == PUBLICATION_CLASS && caller.javaClass.classLoader === this) {
                    synchronized(this) { caller.interrupt() }
                }
                return super.loadClass(name, resolve)
            }
        }
        (loader.loadClass(name).getConstructor().newInstance() as Runnable).run()
    }

    private fun handoff(failOwner: Boolean) {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val calls = AtomicInteger()
        val failure = LinkageError("contributor failed")
        val published = Any()
        val file = lazy(LazyThreadSafetyMode.PUBLICATION) {
            if (calls.incrementAndGet() == 1) {
                started.countDown()
                assertPublicationUnlocked()
                check(finish.await(20, SECONDS))
                if (failOwner) throw failure
            }
            published
        }
        val owner = Request { Registry.publish(file) }
        val waiters = try {
            assertTrue(started.await(5, SECONDS))
            val contenders = List(3) { id ->
                Request {
                    if (id == 1) Thread.currentThread().interrupt()
                    Registry.publish(file) to Thread.currentThread().isInterrupted
                }
            }
            contenders.forEach { it.awaitParked() }
            val independent = Request { Registry.serialize(Any()) { "independent" } }
            assertEquals("independent", independent.finish().getOrThrow())
            assertEquals(1, calls.get())
            assertFalse(file.isInitialized())
            contenders
        } finally {
            finish.countDown()
        }
        val first = owner.finish()
        if (failOwner) assertSame(failure, first.exceptionOrNull()) else assertSame(published, first.getOrThrow())
        waiters.forEachIndexed { index, waiter ->
            val (value, interrupted) = waiter.finish().getOrThrow()
            assertSame(published, value)
            assertEquals(index == 1, interrupted)
        }
        assertSame(published, Registry.publish(file))
        assertEquals(if (failOwner) 2 else 1, calls.get())
    }

    @Test fun threeWorkersInACycleReleaseEveryClaimAfterOneFailure() {
        val calls = AtomicIntegerArray(3)
        val participants = CyclicBarrier(3)
        lateinit var files: List<Lazy<Any>>
        files = List(3) { index ->
            lazy(LazyThreadSafetyMode.PUBLICATION) {
                if (calls.incrementAndGet(index) == 1) {
                    assertPublicationUnlocked()
                    participants.await(5, SECONDS)
                    Registry.publish(files[(index + 1) % files.size])
                }
                Any()
            }
        }
        val requests = files.map { file -> Request { Registry.publish(file) } }
        val results = requests.map { it.finish() }
        val reason = assertIs<IllegalStateException>(results.mapNotNull { it.exceptionOrNull() }.single())
        assertContains(reason.message.orEmpty(), "Recursive Reflekt initialization")
        for ((index, file) in files.withIndex()) {
            val value = Registry.publish(file)
            if (results[index].isSuccess) assertSame(value, results[index].getOrThrow())
            assertSame(value, Registry.serialize(file) { Registry.publish(file) })
        }
        assertEquals(listOf(1, 1, 2), files.indices.map { calls[it] }.sorted())
    }

    @Test fun equalTokensDoNotShareAnOwnerAndFailureReleasesTheNestedClaim() {
        data class Token(val id: Int)
        val outer = Token(1)
        val inner = Token(1)
        val failure = IllegalArgumentException("nested failure")
        Registry.serialize(outer) {
            assertSame(failure, assertFailsWith<IllegalArgumentException> { Registry.serialize(inner) { throw failure } })
            assertFailsWith<IllegalStateException> { Registry.serialize(outer) { fail("unexpected reentry") } }
            assertEquals(42, Registry.serialize(inner) { 42 })
        }
        assertEquals(17, Registry.serialize(outer) { 17 })
    }
}
