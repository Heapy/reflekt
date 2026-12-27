package io.heapy.reflekt

import io.heapy.reflekt.index.ClassCache
import java.net.URLClassLoader
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class ClassCacheTest {
    private val local = ClassCacheTest::class.java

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

    @Test fun racingReadersShareOnePublishedValue() {
        val workers = Executors.newFixedThreadPool(2)
        try {
            for (key in listOf(local, java.sql.Date::class.java)) {
                val barrier = CyclicBarrier(2)
                val loads = AtomicInteger()
                val cache = object : ClassCache<Any>() {
                    override fun compute(type: Class<*>): Any {
                        assertFalse(Thread.holdsLock(this))
                        loads.incrementAndGet()
                        // Force both weak misses to compute before either may publish.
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
