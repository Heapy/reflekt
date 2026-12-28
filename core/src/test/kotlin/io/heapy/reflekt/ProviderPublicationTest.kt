package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.platform.PlatformFallback
import io.heapy.reflekt.resolution.uniqueMember
import java.net.URL
import java.net.URLClassLoader
import java.util.Enumeration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.reflect.typeOf
import kotlin.test.*

class ProviderPublicationTest {
    class Owner

    private class Retained(
        private val unindexed: Boolean = false,
        private val malformedFirst: Boolean = false,
        private val before: (Int) -> Unit = {},
    ) : ReflektIndex {
        val handle = sharedFunctionReference(Owner::class, "plus", "plus(I)I", 2) as SharedFunction
        val builds = AtomicInteger()

        override fun formatVersion(): Int = IndexFormat.VERSION

        override fun register(sink: IndexSink) = sink.addType(Owner::class, "", "", null, 0, null) { table ->
            val id = builds.incrementAndGet()
            before(id)
            table.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            if (unindexed) table.complete(UNINDEXED_PARENT)
            table.addPlain(handle, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Owner>(), typeOf<Int>(),
                PairInvoker { _, delta -> id + (delta as Int) })
            table.plainParameter(null, PARAMETER_INSTANCE)
            if (!malformedFirst || id > 1) table.plainParameter("delta", PARAMETER_VALUE)
        }

        fun entry() = requireNotNull(Lookup(listOf(this)).entry(Owner::class))

        fun verify(entry: TypeEntry) {
            val fn = entry.details.functions.getValue(handle)
            check(builds.get() == 2)
            check(fn === handle.canonical)
            check(fn.call(Owner(), 40) == 42)
            check(handle.invoke(Owner(), 40) == 42)
            if (!unindexed) check(entry.uniqueMember("plus", true)?.call(Owner(), 40) == 42)
        }
    }

    @Test fun reentrantProviderBindsThePublishedDeclarationOnly() {
        lateinit var entry: TypeEntry
        var nested: Any? = null
        val provider = Retained { if (it == 1) nested = entry.details }
        entry = provider.entry()
        assertSame(entry.details, nested)
        provider.verify(entry)
    }

    @Test fun constructorPublicationDoesNotBindADiscardedBody() {
        lateinit var entry: TypeEntry
        val handle = sharedFunctionReference(Owner::class, "<init>", "<init>()V", 0) as SharedFunction
        var nested: Any? = null
        var builds = 0
        val winner = Owner()
        val provider = object : ReflektIndex {
            override fun formatVersion(): Int = IndexFormat.VERSION
            override fun register(sink: IndexSink) = sink.addType(Owner::class, "", "", null, 0, { table ->
                val id = ++builds
                if (id == 1) nested = entry.constructorDetails
                table.complete(COMPLETE_CONSTRUCTORS)
                table.addPlain(handle, FUNCTION_CONSTRUCTOR, typeOf<Owner>(), null, null) {
                    if (id == 2) winner else error("Discarded constructor")
                }
            }) { error("Member table initialized by a constructor lookup") }
        }
        entry = requireNotNull(Lookup(listOf(provider)).entry(Owner::class))
        assertSame(entry.constructorDetails, nested)
        assertSame(entry.constructorDetails.functions.getValue(handle), handle.canonical)
        assertSame(winner, handle.invoke())
        assertSame(winner, entry.constructors.single?.call())
        assertEquals(2, builds)
    }

    @Test fun malformedFirstBodyDoesNotPoisonALaterRetry() {
        val provider = Retained(malformedFirst = true)
        val entry = provider.entry()
        assertFailsWith<IllegalArgumentException> { entry.details }
        assertNull(provider.handle.canonical)
        provider.verify(entry)
    }

    @Test fun delayedInitializerReturnsTheWinningBinding() {
        val first = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val provider = Retained { id ->
            if (id == 1) {
                first.countDown()
                check(resume.await(10, SECONDS))
            }
        }
        val entry = provider.entry()
        val delayed = FutureTask { checkedPublication { entry.details } }
        val winner = FutureTask { checkedPublication { entry.details } }
        thread(isDaemon = true) { delayed.run() }
        val published = try {
            assertTrue(first.await(5, SECONDS))
            thread(isDaemon = true) { winner.run() }
            winner.awaitPublication(5)
        } finally {
            resume.countDown()
        }
        assertSame(published, delayed.awaitPublication(5))
        provider.verify(entry)
    }

    @Test fun aFailedFallbackLookupLeavesTheHandleFreeForRetry() {
        val probe = Retry::class.java
        val classes = listOf(probe, ReflektIndex::class.java, Class.forName(PUBLICATION_CLASS), Unit::class.java)
        val urls = classes.map { it.protectionDomain.codeSource.location }.distinct().toTypedArray()
        val loader = object : URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
            var pending = true
            override fun getResources(name: String): Enumeration<URL> {
                if (pending && name == "META-INF/services/" + PlatformFallback::class.java.name) {
                    pending = false
                    error("retry fallback")
                }
                return super.getResources(name)
            }
        }
        loader.use {
            (it.loadClass(probe.name).getDeclaredConstructor().newInstance() as Runnable).run()
            assertFalse(loader.pending)
        }
    }

    class Retry : Runnable {
        override fun run() {
            val provider = Retained(unindexed = true)
            installReflektIndex(provider)
            val entry = requireNotNull(indexedEntry(Owner::class))
            val failure = runCatching { entry.details }.exceptionOrNull()
            check(failure?.message == "retry fallback") { "Wrong first failure: $failure" }
            check(provider.handle.canonical == null) { "Bound a discarded initializer" }
            provider.verify(entry)
        }
    }
}
