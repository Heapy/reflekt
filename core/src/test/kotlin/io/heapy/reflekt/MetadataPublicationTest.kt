package io.heapy.reflekt

import io.heapy.reflekt.index.Catalog
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.metadata.ClassMetadata
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.ClassModifiers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.*

private val publicationFixture get() = 1

class MetadataPublicationTest {
    private enum class Target { MEMBERS, CONSTRUCTORS, TOP_LEVEL }

    private fun metadata(target: Target, initialize: (MetadataBuilder) -> Unit): () -> ClassMetadata {
        if (target == Target.TOP_LEVEL) {
            val declaration = Catalog { addProperty(::publicationFixture, initialize) }.topLevel.values.single().values.single()
            return { declaration.value }
        }
        val entry = TypeEntry(
            MetadataPublicationTest::class, emptyList(), emptyList(), null, ClassModifiers(0), initialize, initialize,
        )
        return if (target == Target.CONSTRUCTORS) ({ entry.constructorDetails }) else ({ entry.details })
    }

    @Test fun reentrantResolutionPublishesExactlyOneIdentity() {
        for (target in Target.entries) {
            var entered = false
            lateinit var nested: ClassMetadata
            lateinit var read: () -> ClassMetadata
            read = metadata(target) {
                if (!entered) {
                    entered = true
                    nested = read()
                }
            }
            assertSame(read(), nested, target.name)
            assertSame(nested, read(), target.name)
        }
    }

    @Test fun failureLeavesTheInitializerAvailableForRetry() {
        for (target in Target.entries) {
            var attempts = 0
            val failure = LinkageError(target.name)
            val read = metadata(target) { if (++attempts == 1) throw failure }
            assertSame(failure, assertFails { read() })
            assertSame(read(), read())
            assertEquals(2, attempts)
        }
    }

    @Test fun aFailingOuterInitializerCannotClearAReentrantPublication() {
        for (target in Target.entries) {
            var attempts = 0
            val failure = IllegalStateException(target.name)
            lateinit var nested: ClassMetadata
            lateinit var read: () -> ClassMetadata
            read = metadata(target) {
                if (++attempts == 1) {
                    nested = read()
                    throw failure
                }
            }
            assertSame(failure, assertFails { read() })
            assertSame(nested, read())
            assertEquals(2, attempts)
        }
    }

    @Test fun aClassInitializerCanReadMetadataWhileTheOriginalBuilderWaitsForIt() {
        for (target in Target.entries) {
            val first = AtomicBoolean(true)
            val entered = CountDownLatch(1)
            val resume = CountDownLatch(1)
            val read = metadata(target) {
                // A generated annotation can read an enum field and wait for its class initializer.
                if (first.getAndSet(false)) {
                    entered.countDown()
                    check(resume.await(10, SECONDS))
                }
            }
            val owner = FutureTask { read() }
            val initializer = FutureTask { read() }
            thread(isDaemon = true) { owner.run() }
            val observed = try {
                assertTrue(entered.await(5, SECONDS))
                thread(isDaemon = true) { initializer.run() }
                initializer.get(5, SECONDS)
            } finally {
                resume.countDown()
            }
            assertSame(observed, owner.get(5, SECONDS), target.name)
            assertSame(observed, read(), target.name)
        }
    }
}
