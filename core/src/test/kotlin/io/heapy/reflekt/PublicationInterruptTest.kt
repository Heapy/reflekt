package io.heapy.reflekt

import io.heapy.reflekt.index.Registry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.test.*

class PublicationInterruptTest {
    private fun table(name: String): Map<*, *> {
        val field = Class.forName(PUBLICATION_CLASS).getDeclaredField(name)
        check(field.trySetAccessible())
        return assertIs<Map<*, *>>(field.get(Registry))
    }

    @Test fun interruptedOwnershipAcquisitionNeverInvokesAnApplicationHook() {
        val lock = table("owners")
        val result = FutureTask { checkedPublication { Registry.serialize(Any()) { Thread.currentThread().isInterrupted } } }
        val waiter = object : Thread(result) {
            override fun interrupt() {
                if (currentThread() === this) error("application hook during ownership acquisition")
                super.interrupt()
            }
        }
        synchronized(lock) {
            waiter.isDaemon = true
            waiter.start()
            awaitPublisher(waiter, result, Thread.State.BLOCKED)
            waiter.interrupt()
        }
        assertTrue(result.awaitPublication(5))
    }

    @Test fun restoringAnInterruptAllowsOtherProvidersToPublish() {
        val result = interruptedClaim(Any(), initiallyInterrupted = true) { publishElsewhere(Any()) }
        assertTrue(result.awaitPublication(5))
    }

    @Test fun interruptionWhileParkedAllowsTheSameTargetToPublishBeforeRetry() {
        val token = Any()
        val result = interruptedClaim(token, initiallyInterrupted = false) { publishElsewhere(token) }
        assertTrue(result.awaitPublication(5))
    }

    @Test fun aThrowingReentrantInterruptCannotStrandAClaim() {
        val token = Any()
        val marker = LinkageError("interrupt callback")
        val result = interruptedClaim(token, initiallyInterrupted = false) {
            Registry.serialize(token) {
                assertFailsWith<IllegalStateException> { Registry.serialize(token) { fail("recursive claim") } }
                throw marker
            }
        }
        assertSame(marker, assertFailsWith<ExecutionException> { result.awaitPublication(5) }.cause)
        publishElsewhere(token)
        publishElsewhere(Any())
    }

    private fun publishElsewhere(token: Any) {
        val request = FutureTask { checkedPublication { Registry.serialize(token) { "ready" } } }
        thread(isDaemon = true) { request.run() }
        assertEquals("ready", request.awaitPublication(3))
    }

    private fun interruptedClaim(token: Any, initiallyInterrupted: Boolean, onRestore: () -> Unit): FutureTask<Boolean> {
        var restorations = 0
        val result = FutureTask {
            if (initiallyInterrupted) Thread.currentThread().interrupt()
            Registry.serialize(token) {
                assertEquals(1, restorations)
                Thread.currentThread().isInterrupted
            }
        }
        val waiter = object : Thread(result) {
            @Volatile var armed = false
            override fun interrupt() {
                if (armed && currentThread() === this) {
                    // This is application code, even when called by a JDK synchronizer.
                    armed = false
                    restorations++
                    val owners = table("owners")
                    assertFalse(Thread.holdsLock(owners))
                    synchronized(owners) {
                        assertFalse(token in owners)
                        assertFalse(this in table("waiting"))
                        assertFalse(token in table("contested"))
                    }
                    onRestore()
                }
                super.interrupt()
            }
        }
        Registry.serialize(token) {
            waiter.isDaemon = true
            waiter.start()
            awaitPublisher(waiter, result)
            if (!initiallyInterrupted) {
                waiter.interrupt()
                awaitPublisher(waiter, result)
            }
            // Loading a class with a pending interrupt can itself restore the flag before parking.
            waiter.armed = true
        }
        return result
    }

    @Test fun waitingForAMetadataFileLetsItsPoolRunIndependentWork() {
        checkPool(ForkJoinPool(1), canCompensate = true)
    }

    @Test fun aPoolAtItsThreadLimitStillWaitsForPublication() {
        checkPool(ForkJoinPool(1, ForkJoinPool.defaultForkJoinWorkerThreadFactory, null, false,
            1, 1, 1, null, 60, SECONDS), canCompensate = false)
    }

    private fun checkPool(pool: ForkJoinPool, canCompensate: Boolean) {
        val token = Any()
        val worker = FutureTask { Thread.currentThread() }
        val request = FutureTask {
            worker.run()
            checkedPublication { Registry.serialize(token) { "published" } }
        }
        try {
            Registry.serialize(token) {
                pool.execute(request)
                awaitPublisher(worker.get(5, SECONDS), request)
                if (canCompensate) {
                    val next = pool.submit<String> { checkedPublication { Registry.serialize(Any()) { "independent" } } }
                    assertEquals("independent", next.awaitPublication(5))
                }
            }
            assertEquals("published", request.awaitPublication(5))
        } finally {
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(5, SECONDS))
        }
    }

    @Test fun anInterruptedWaiterGetsThePublishedValueAndKeepsItsInterruptFlag() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val value = lazy(LazyThreadSafetyMode.PUBLICATION) {
            entered.countDown()
            assertPublicationUnlocked()
            check(resume.await(10, SECONDS))
            Any()
        }
        assertPublicationUnlocked()
        val publisher = FutureTask { checkedPublication { Registry.publish(value) } }
        thread(isDaemon = true) { publisher.run() }
        val result = FutureTask {
            Thread.currentThread().interrupt()
            checkedPublication { Registry.publish(value) to Thread.currentThread().isInterrupted }
        }
        try {
            assertTrue(entered.await(5, SECONDS))
            val waiter = thread(isDaemon = true) { result.run() }
            awaitPublisher(waiter, result)
        } finally {
            resume.countDown()
        }
        val (seen, interrupted) = result.awaitPublication(5)
        assertSame(publisher.awaitPublication(5), seen)
        assertTrue(interrupted)
    }

    private fun awaitPublisher(waiter: Thread, result: FutureTask<*>, state: Thread.State = Thread.State.WAITING) {
        val deadline = System.nanoTime() + SECONDS.toNanos(5)
        while (!result.isDone && System.nanoTime() < deadline) {
            if (waiter.state == state && !waiter.isInterrupted) return
            Thread.yield()
        }
        if (result.isDone) result.get()
        fail("Waiter never reached the publisher")
    }
}
