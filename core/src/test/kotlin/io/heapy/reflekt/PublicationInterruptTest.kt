package io.heapy.reflekt

import io.heapy.reflekt.index.Registry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.test.*

class PublicationInterruptTest {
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
            val deadline = System.nanoTime() + SECONDS.toNanos(5)
            while (!result.isDone && waiter.state != Thread.State.WAITING && System.nanoTime() < deadline) {
                Thread.sleep(1)
            }
            assertTrue(result.isDone || waiter.state == Thread.State.WAITING, "Waiter never reached the publisher")
        } finally {
            resume.countDown()
        }
        val (seen, interrupted) = result.awaitPublication(5)
        assertSame(publisher.awaitPublication(5), seen)
        assertTrue(interrupted)
    }
}
