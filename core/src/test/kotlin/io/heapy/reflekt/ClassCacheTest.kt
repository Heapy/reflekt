package io.heapy.reflekt

import io.heapy.reflekt.index.ClassCache
import java.lang.ref.WeakReference
import java.net.URLClassLoader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class ClassCacheTest {
    private val local = ClassCacheTest::class.java

    @Test fun theMonitorProbeRejectsAnOperationThatNeedsTheCallersLock() {
        val lock = Any()
        val finished = CountDownLatch(1)
        val failure = assertFailsWith<AssertionError> {
            whileMonitorHeld(lock, 5) { synchronized(lock) { finished.countDown() } }
        }
        assertContains(failure.message.orEmpty(), "Lookup waited")
        assertTrue(finished.await(5, TimeUnit.SECONDS))
    }

    private fun childOf(parent: ClassLoader?): Class<*> =
        object : URLClassLoader(arrayOf(local.protectionDomain.codeSource.location), parent) {
            fun defineCopy(): Class<*> = findClass(local.name)
        }.use { it.defineCopy() }

    private fun verifyMiss(key: Class<*>, expectedCalls: Int) {
        val failure = IllegalStateException("retry")
        var calls = 0
        val cache = object : ClassCache<Any?>() {
            override fun compute(type: Class<*>): Any? {
                if (++calls == 1) throw failure
                return null
            }
        }
        assertSame(failure, assertFailsWith<IllegalStateException> { cache[key] })
        repeat(2) { assertNull(cache[key]) }
        assertEquals(expectedCalls, calls)
    }

    @Test fun ownAndDescendantClassesCacheNullAfterRetry() {
        val child = childOf(local.classLoader)
        val grandchild = childOf(child.classLoader)
        for (key in listOf(local, child, grandchild)) verifyMiss(key, expectedCalls = 2)
    }

    @Test fun parentAndBootstrapMissesStayWeak() {
        verifyMiss(java.sql.Date::class.java, expectedCalls = 3)
        verifyMiss(Any::class.java, expectedCalls = 3)
    }

    @Test fun closedSiblingMissesStayWeak() {
        verifyMiss(childOf(local.classLoader.parent), expectedCalls = 3)
    }

    @Test fun sharingBootstrapResultsDoesNotRetainOtherParentsOrSiblings() {
        val calls = mutableListOf<Class<*>>()
        val cache = object : ClassCache<Boolean?>() {
            override fun sharedParent(owner: ClassLoader?) = owner == null
            override fun compute(type: Class<*>): Boolean? {
                calls += type
                return null
            }
        }
        val parent = java.sql.Date::class.java
        val sibling = childOf(local.classLoader.parent)
        repeat(2) {
            assertNull(cache[Any::class.java])
            assertNull(cache[parent])
            assertNull(cache[sibling])
        }
        assertEquals(listOf(Any::class.java, parent, sibling, parent, sibling), calls)
    }

    @Test fun repeatedForeignMissDoesNotWaitForAnEmptyCacheMonitor() {
        val calls = AtomicInteger()
        val cache = object : ClassCache<Any?>() {
            override fun compute(type: Class<*>): Any? {
                calls.incrementAndGet()
                return null
            }
        }
        for (key in listOf(Any::class.java, childOf(local.classLoader.parent))) {
            assertNull(cache[key])
            assertNull(cache.weakEntries(), "A foreign miss must leave the empty cache unallocated")
            val before = calls.get()
            assertNull(whileMonitorHeld(cache, 10) { cache[key] })
            assertEquals(before + 1, calls.get())
        }
    }

    @Test fun foreignMissSeesAValuePublishedDuringCompute() {
        val started = CountDownLatch(1)
        val published = CountDownLatch(1)
        val cache = object : ClassCache<Any?>() {
            override fun compute(type: Class<*>): Any? {
                if (started.count == 0L) return Any()
                started.countDown()
                assertTrue(published.await(10, TimeUnit.SECONDS))
                return null
            }
        }
        val key = Any::class.java
        val worker = Executors.newSingleThreadExecutor()
        try {
            val miss = worker.submit<Any?> { cache[key] }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            val value = assertNotNull(cache[key])
            published.countDown()
            assertSame(value, miss.get(10, TimeUnit.SECONDS))
            assertSame(value, cache[key])
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun aDelayedWeakMissRechecksEvictionBeforeChoosingThePublishedValue() {
        val key = java.sql.Date::class.java
        val worker = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        try {
            for (evictAgain in listOf(false, true)) {
                val started = CountDownLatch(1)
                val resume = CountDownLatch(1)
                val calls = AtomicInteger()
                val cache = object : ClassCache<Any>() {
                    override fun compute(type: Class<*>): Any {
                        assertFalse(Thread.holdsLock(this))
                        if (calls.incrementAndGet() == 2) {
                            started.countDown()
                            check(resume.await(10, TimeUnit.SECONDS))
                        }
                        return Any()
                    }
                }
                fun reference() = assertIs<WeakReference<*>>(cache.weakEntries()?.get(key))
                val original = cache[key]
                assertSame(original, reference().get())
                reference().clear()
                val pending = worker.submit<Any> { cache[key] }
                val earlier = try {
                    assertTrue(started.await(5, TimeUnit.SECONDS))
                    cache[key].also {
                        assertNotSame(original, it)
                        assertSame(it, reference().get())
                        if (evictAgain) reference().clear()
                    }
                } finally {
                    resume.countDown()
                }
                val published = pending.awaitPublication(5)
                if (evictAgain) assertNotSame(earlier, published) else assertSame(earlier, published)
                assertSame(published, reference().get())
                assertSame(published, cache[key])
                assertEquals(3, calls.get())
            }
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun racingReadersShareOnePublishedValue() {
        val workers = Executors.newFixedThreadPool(2)
        try {
            for (key in listOf(local, java.sql.Date::class.java)) {
                val barrier = CyclicBarrier(2)
                val loads = AtomicInteger()
                val cache = object : ClassCache<Any>() {
                    override fun compute(type: Class<*>): Any {
                        assertFalse(Thread.holdsLock(this))
                        // Force both weak misses to compute before either may publish.
                        assertTrue(loads.incrementAndGet() <= 2, "A warm hit started a third computation")
                        if (type !== local) barrier.await(10, TimeUnit.SECONDS)
                        return Any()
                    }
                }
                val results = List(2) {
                    workers.submit<Any> {
                        barrier.await(10, TimeUnit.SECONDS)
                        cache[key]
                    }
                }.map { it.get(20, TimeUnit.SECONDS) }
                assertSame(results.first(), results.last())
                val count = loads.get()
                assertSame(results.first(), cache[key])
                assertEquals(count, loads.get())
            }
        } finally {
            workers.shutdownNow()
        }
    }
}
