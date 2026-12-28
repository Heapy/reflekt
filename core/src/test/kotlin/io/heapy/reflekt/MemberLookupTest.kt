package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.indexedAccessible
import io.heapy.reflekt.resolution.setIndexedAccessible
import io.heapy.reflekt.resolution.uniqueMember
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.typeOf
import kotlin.test.*

class MemberLookupTest {
    private fun entry(initialize: (MetadataBuilder) -> Unit) =
        TypeEntry(MemberLookupTest::class, emptyList(), emptyList(), null, ClassModifiers(0), null, initialize)

    @Test fun aReentrantMetadataReadCanPublishTheNameTableBeforeTheOuterLookupResumes() {
        var calls = 0
        lateinit var subject: TypeEntry
        val handle = object : FunctionReferenceImpl(0, javaClass, "item", "item()I", 0) {}
        subject = entry { builder ->
            val generation = ++calls
            if (generation == 1) assertEquals(2, subject.unique("item")?.call())
            builder.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            builder.addPlain(handle, FUNCTION_PUBLIC, typeOf<Int>(), null, null) { generation }
        }
        val published = assertNotNull(subject.unique("item"))
        assertEquals(2, published.call())
        assertSame(published, subject.details.functions.getValue(handle))
        assertSame(published, subject.unique("item"))
        assertEquals(2, calls)
    }

    private class Row(var first: Int, var second: Int) { fun read() = first }

    @Test fun aCachedMemberSelectionDoesNotRevisitUserKeysOrTheSetterTable() {
        var hashes = 0
        val handle = object : FunctionReferenceImpl(1, Row::class.java, "read", "read()I", 0) {
            override fun hashCode() = super.hashCode().also { hashes++ }
        }
        val subject = TypeEntry(Row::class, emptyList(), emptyList(), null, ClassModifiers(0), null) { builder ->
            builder.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            builder.addPlain(handle, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Row>(), null) { (it[0] as Row).read() }
            builder.plainParameter(null, PARAMETER_INSTANCE)
            for (ref in listOf(Row::first, Row::second)) {
                builder.addPlain(ref, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<Row>(), null) { ref.get(it[0] as Row) }
                builder.plainParameter(null, PARAMETER_INSTANCE)
                builder.addPlain(ref, FUNCTION_SETTER, typeOf<Unit>(), typeOf<Row>(), typeOf<Int>()) {
                    ref.set(it[0] as Row, it[1] as Int)
                }
                builder.plainParameter(null, PARAMETER_INSTANCE)
                builder.plainParameter("value", PARAMETER_VALUE)
            }
        }
        val selection = assertNotNull(subject.selectMembers(ClassOperation.MEMBER_FUNCTIONS))
        assertSame(handle, selection.single())
        val initial = hashes
        assertSame(selection, subject.selectMembers(ClassOperation.MEMBER_FUNCTIONS))
        assertEquals(initial, hashes)
    }

    @Test fun lookupPublishesOneCompleteTableAfterFailure() {
        val reads = AtomicInteger()
        val handle = object : FunctionReferenceImpl(0, javaClass, "item", "item()I", 0) {
            override fun hashCode() = 1
            override val name: String get() {
                check(reads.incrementAndGet() > 1) { "First name lookup failed" }
                return "item"
            }
        }
        val subject = entry {
            it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            it.add(handle, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { 42 }
        }
        subject.details
        assertEquals(0, reads.get())
        assertFailsWith<IllegalStateException> { subject.uniqueMember("item", invoke = false) }
        assertPublicationUnlocked()
        val workers = Executors.newFixedThreadPool(8)
        val ready = CountDownLatch(1)
        try {
            val tasks = List(8) {
                workers.submit {
                    ready.await()
                    checkedPublication {
                        repeat(128) {
                            assertSame(handle, subject.uniqueMember("item", invoke = false))
                            assertEquals(42, subject.uniqueMember("item", invoke = true)?.call())
                            assertNull(subject.uniqueMember("missing", invoke = true))
                        }
                    }
                }
            }
            ready.countDown()
            tasks.forEach { it.awaitPublication(30) }
        } finally {
            workers.shutdownNow()
        }
        assertEquals(2, reads.get())
    }

    @Test fun cyclicNamesCannotBlockBothProvidersOrPublishAPartialTable() {
        val barrier = CountDownLatch(2)
        val owners = arrayOfNulls<TypeEntry>(2)
        val references = List(2) { i ->
            object : FunctionReferenceImpl(0, javaClass, "item", "item()I", 0) {
                val first = AtomicBoolean(true)
                override fun hashCode() = 1
                override val name get(): String {
                    if (first.compareAndSet(true, false)) {
                        assertPublicationUnlocked()
                        barrier.countDown()
                        check(barrier.await(10, TimeUnit.SECONDS))
                        owners[1 - i]!!.uniqueMember("item", invoke = false)
                    }
                    return "item"
                }
            }
        }
        references.forEachIndexed { i, handle ->
            owners[i] = entry {
                it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
                it.add(handle, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { i }
            }
            owners[i]!!.details
        }
        assertPublicationUnlocked()
        val pool = Executors.newFixedThreadPool(2) { Thread(it).apply { isDaemon = true } }
        try {
            val attempts = owners.map { owner ->
                pool.submit<Throwable?> {
                    runCatching { checkedPublication { owner!!.uniqueMember("item", false) } }.exceptionOrNull()
                }
            }
            val failures = attempts.mapNotNull { it.awaitPublication(15) }
            assertEquals(1, failures.size)
            assertIs<IllegalStateException>(failures.single())
            for (i in owners.indices) {
                assertSame(references[i], owners[i]!!.uniqueMember("item", false))
                assertEquals(i, owners[i]!!.uniqueMember("item", true)?.call())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun onlyCompleteUnambiguousNamesCanSkipEnumerationWithIsolatedAccess() {
        val first = FunctionReferenceImpl(0, javaClass, "item", "item()I", 0)
        val second = FunctionReferenceImpl(1, javaClass, "item", "item(I)I", 0)
        val secret = FunctionReferenceImpl(0, javaClass, "secret", "secret()I", 0)
        val shadow = FunctionReferenceImpl(0, javaClass, "shadow", "shadow()I", 0)
        val overload = FunctionReferenceImpl(1, javaClass, "shadow", "shadow(I)I", 0)
        val complete = entry {
            it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            it.add(first, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { 1 }
            it.add(second, typeOf<(Int) -> Int>(), FUNCTION_PUBLIC, emptyList()) { 2 }
            it.add(secret, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { 3 }
            it.add(shadow, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { 4 }
            it.add(overload, typeOf<(Int) -> Int>(), FUNCTION_PUBLIC, emptyList()) { 5 }
        }
        val partial = entry {
            it.complete(COMPLETE_FUNCTIONS)
            it.add(first, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { 1 }
            it.add(secret, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { 3 }
        }
        for (immediate in listOf(false, true)) {
            assertNull(complete.uniqueMember("item", immediate))
            assertNull(complete.uniqueMember("shadow", immediate))
            assertNull(partial.uniqueMember("item", immediate))
            assertNull(partial.uniqueMember("secret", immediate))
            assertNull(complete.unique("secret"))
            val read = assertNotNull(complete.uniqueMember("secret", immediate))
            assertNotSame(secret, read)
            assertFalse(indexedAccessible(read))
            assertFailsWith<IllegalAccessException> { read.call() }
            setIndexedAccessible(read, true)
            assertEquals(3, read.call())
            for (invoke in listOf(false, true)) {
                val other = assertNotNull(complete.uniqueMember("secret", invoke))
                assertNotSame(read, other)
                assertFalse(indexedAccessible(other))
                assertFailsWith<IllegalAccessException> { other.call() }
            }
            setIndexedAccessible(read, false)
            assertFailsWith<IllegalAccessException> { read.call() }
        }
    }
}
