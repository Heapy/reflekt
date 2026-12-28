package io.heapy.reflekt

import io.heapy.reflekt.index.Registry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.test.*

/** A broken unlock must not leave the test process holding the global registry lock. */
class LockProbe : Runnable {
    override fun run() {
        val field = Registry::class.java.getDeclaredField("publication")
        check(field.trySetAccessible())
        val lock = assertIs<ReentrantLock>(field.get(Registry))
        val token = Any()
        Registry.serialize(token) { assertFalse(lock.isHeldByCurrentThread) }
        assertFalse(lock.isHeldByCurrentThread)
        val failure = IllegalArgumentException("bad contributor")
        assertSame(failure, assertFailsWith<IllegalArgumentException> {
            Registry.serialize(token) {
                assertFalse(lock.isHeldByCurrentThread)
                throw failure
            }
        })
        assertFalse(lock.isHeldByCurrentThread)
        val condition = Registry::class.java.getDeclaredField("finished")
        check(condition.trySetAccessible())
        assertNull(condition.get(Registry), "Uncontended requests initialized the condition")
    }
}

class RegistryHandoffTest {
    private class Request<T>(operation: () -> T) {
        private val result = FutureTask { runCatching(operation) }
        private val worker = thread(isDaemon = true) { result.run() }

        fun awaitParked() {
            val deadline = System.nanoTime() + SECONDS.toNanos(5)
            while (!result.isDone && System.nanoTime() < deadline) {
                if (worker.state == Thread.State.WAITING) return
                Thread.sleep(1)
            }
            fail("Contender never parked behind the file owner")
        }

        fun finish() = result.get(5, SECONDS)
    }

    @Test fun allContendersObserveTheWinnersValueAfterSuccess() = handoff(failOwner = false)

    @Test fun failedOwnerWakesAllContendersForOneSuccessfulRetry() = handoff(failOwner = true)

    @Test fun noPublicationLockEscapesIntoProviderCodeOrItsCaller() {
        val name = LockProbe::class.java.name
        val loader = ScopeClasses(javaClass.classLoader, name, Registry::class.java.name)
        val probe = loader.loadClass(name).getConstructor().newInstance() as Runnable
        probe.run()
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
