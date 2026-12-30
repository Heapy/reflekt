package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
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
        TypeEntry(MemberLookupTest::class, emptyList(), emptyList(), null, 0, null, initialize)

    @Test fun aReentrantMetadataReadCanPublishTheNameTableBeforeTheOuterLookupResumes() {
        var calls = 0
        var reads = 0
        lateinit var subject: TypeEntry
        val handle = object : FunctionReferenceImpl(0, javaClass, "item", "item()I", 0) {
            override fun hashCode() = 1
            override val name get() = "item".also { reads++ }
        }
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
        assertEquals(1, reads)
    }

    private class Row(var first: Int, var second: Int) { fun read() = first }

    @Test fun aCachedMemberSelectionDoesNotRevisitUserKeysOrTheSetterTable() {
        var hashes = 0
        val handle = object : FunctionReferenceImpl(1, Row::class.java, "read", "read()I", 0) {
            override fun hashCode() = super.hashCode().also { hashes++ }
        }
        val subject = TypeEntry(Row::class, emptyList(), emptyList(), null, 0, null) { builder ->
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

    @Test fun restrictedNameLookupReusesTheDeclarationWithoutRehashingItsReference() {
        var hashes = 0
        val key = object : FunctionReferenceImpl(0, javaClass, "secret", "secret()I", 0) {
            override fun hashCode() = super.hashCode().also { hashes++ }
        }
        val subject = entry {
            it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            it.add(key, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { 42 }
            it.add(Row::read, typeOf<(Row) -> Int>(), FUNCTION_PUBLIC, emptyList()) { 1 }
            it.plainParameter(null, PARAMETER_INSTANCE)
        }
        val first = assertNotNull(subject.uniqueMember("secret", false))
        setIndexedAccessible(first, true)
        val initial = hashes
        val second = assertNotNull(subject.uniqueMember("secret", false))
        assertEquals(initial, hashes)
        assertFailsWith<IllegalAccessException> { second.call() }
        assertEquals(42, first.call())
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
        assertSame(handle, subject.uniqueMember("item", invoke = false))
        assertEquals(2, reads.get())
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

    private fun provider(handle: FunctionReferenceImpl, extra: (MetadataBuilder) -> Unit = {}): TypeEntry {
        val provider = object : ReflektIndex {
            override fun formatVersion(): Int = IndexFormat.VERSION
            override fun register(sink: IndexSink) =
                sink.addType(MemberLookupTest::class, "", "", null, 0, null) { table ->
                    table.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
                    table.add(handle, typeOf<() -> Int>(), FUNCTION_PUBLIC, emptyList()) { 42 }
                    extra(table)
                }
        }
        return requireNotNull(Lookup(listOf(provider)).entry(MemberLookupTest::class))
    }

    @Test fun aNameCallbackMayWaitForLookupOnAnotherThread() {
        val worker = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        try {
            // The worker has no inherited lookup context. Only the getter can choose the exposed name.
            worker.submit { }.awaitPublication(5)
            for (exposed in listOf("item", "other")) {
                lateinit var owner: TypeEntry
                val reads = AtomicInteger()
                val handle = object : FunctionReferenceImpl(0, javaClass, "stored", "stored()I", 0) {
                    override fun hashCode() = 1
                    override val name get(): String {
                        if (reads.incrementAndGet() == 1) {
                            val nested = worker.submit<Any?> { checkedPublication { owner.uniqueMember("item", invoke = false) } }
                            assertSame(if (exposed == "item") this else null, nested.awaitPublication(5))
                        }
                        return exposed
                    }
                }
                owner = provider(handle)
                assertSame(handle, owner.uniqueMember(exposed, false))
                assertEquals(42, owner.uniqueMember(exposed, true)?.call())
                assertEquals(2, reads.get())
            }
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun aSlowNameCallbackCannotBlockAConcurrentColdReader() {
        val first = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val reads = AtomicInteger()
        val handle = object : FunctionReferenceImpl(0, javaClass, "stored", "stored()I", 0) {
            override fun hashCode() = 1
            override val name get(): String {
                if (reads.incrementAndGet() == 1) {
                    first.countDown()
                    check(resume.await(10, TimeUnit.SECONDS))
                    return "loser"
                }
                return "winner"
            }
        }
        val owner = provider(handle)
        assertPublicationUnlocked()
        val pool = Executors.newFixedThreadPool(2) { Thread(it).apply { isDaemon = true } }
        try {
            val slow = pool.submit<Any?> { checkedPublication { owner.uniqueMember("winner", false) } }
            try {
                assertTrue(first.await(5, TimeUnit.SECONDS))
                val fast = pool.submit<Any?> { checkedPublication { owner.uniqueMember("winner", false) } }
                assertSame(handle, fast.awaitPublication(5))
            } finally {
                resume.countDown()
            }
            assertSame(handle, slow.awaitPublication(5))
            repeat(128) {
                assertSame(handle, owner.uniqueMember("winner", false))
                assertEquals(42, owner.uniqueMember("winner", true)?.call())
                assertNull(owner.uniqueMember("loser", false))
            }
            assertEquals(2, reads.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun concurrentBuildersPublishOneMatchingPublicAndRestrictedTable() {
        val count = 8
        val started = CountDownLatch(count)
        val publicReads = AtomicInteger()
        val privateReads = AtomicInteger()
        val candidate = ThreadLocal<Int>()
        val visible = object : FunctionReferenceImpl(0, javaClass, "item", "item()I", 0) {
            override fun hashCode() = 1
            override val name get(): String {
                val id = publicReads.incrementAndGet()
                candidate.set(id)
                started.countDown()
                check(started.await(5, TimeUnit.SECONDS))
                return "item$id"
            }
        }
        val secret = object : FunctionReferenceImpl(0, javaClass, "secret", "secret()I", 0) {
            override fun hashCode() = 2
            override val name get(): String {
                privateReads.incrementAndGet()
                val id = candidate.get() ?: return "secret"
                candidate.remove()
                return "secret$id"
            }
        }
        val owner = provider(visible) {
            it.add(secret, typeOf<() -> Int>(), FUNCTION_PRIVATE, emptyList()) { 7 }
        }
        owner.details
        assertEquals(0, publicReads.get())
        assertEquals(0, privateReads.get())
        val pool = Executors.newFixedThreadPool(count) { Thread(it).apply { isDaemon = true } }
        try {
            val tasks = List(count) {
                pool.submit<Int> {
                    val id = (1..count).single { owner.uniqueMember("item$it", false) != null }
                    assertSame(visible, owner.uniqueMember("item$id", false))
                    assertEquals(id, (1..count).single { owner.uniqueMember("secret$it", false) != null })
                    val granted = assertNotNull(owner.uniqueMember("secret$id", false))
                    assertFalse(indexedAccessible(granted))
                    setIndexedAccessible(granted, true)
                    assertEquals(7, granted.call())
                    val fresh = assertNotNull(owner.uniqueMember("secret$id", false))
                    assertNotSame(granted, fresh)
                    assertFalse(indexedAccessible(fresh))
                    id
                }
            }
            val winner = tasks.map { it.awaitPublication(10) }.distinct().single()
            assertEquals(42, owner.uniqueMember("item$winner", true)?.call())
            assertEquals(count, publicReads.get())
            assertEquals(count, privateReads.get())
            val fresh = assertNotNull(owner.uniqueMember("secret$winner", false))
            assertFailsWith<IllegalAccessException> { fresh.call() }
            // The access error names its target independently of table construction.
            assertEquals(count + 1, privateReads.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun recursiveNameFailsBeforeASecondCallbackAndCanRetry() {
        lateinit var owner: TypeEntry
        val reads = AtomicInteger()
        val handle = object : FunctionReferenceImpl(0, javaClass, "item", "item()I", 0) {
            override fun hashCode() = 1
            override val name get(): String {
                if (reads.incrementAndGet() == 1) owner.uniqueMember("item", false)
                return "item"
            }
        }
        owner = provider(handle)
        val failure = assertFailsWith<IllegalStateException> { owner.uniqueMember("item", false) }
        assertContains(failure.message.orEmpty(), "Recursive Reflekt initialization")
        assertEquals(1, reads.get())
        assertSame(handle, owner.uniqueMember("item", false))
        assertEquals(42, owner.uniqueMember("item", true)?.call())
        assertEquals(2, reads.get())
    }

    @Test fun aSetterHashCallbackMayWaitForASecondNameReader() {
        val worker = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        try {
            lateinit var owner: TypeEntry
            val armed = AtomicBoolean()
            val handle = object : FunctionReferenceImpl(0, javaClass, "item", "item()I", 0) {
                override fun hashCode(): Int {
                    if (armed.compareAndSet(true, false)) {
                        val nested = worker.submit<Any?> { checkedPublication { owner.uniqueMember("item", false) } }
                        assertSame(this, nested.awaitPublication(5))
                    }
                    return 1
                }
            }
            owner = provider(handle) { table ->
                // Two setter entries force a hashed lookup in requiresView.
                for (field in listOf(Row::first, Row::second)) {
                    table.add(field, typeOf<(Row, Int) -> Unit>(), FUNCTION_SETTER, emptyList()) {
                        field.set(it[0] as Row, it[1] as Int)
                    }
                    table.plainParameter(null, PARAMETER_INSTANCE)
                    table.plainParameter("value", PARAMETER_VALUE)
                }
            }
            owner.details
            armed.set(true)
            assertSame(handle, owner.uniqueMember("item", false))
            assertFalse(armed.get())
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun cyclicNamesCannotBlockBothProvidersOrPublishAPartialTable() {
        val barrier = CountDownLatch(2)
        val nested = CountDownLatch(2)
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
                        assertNotNull(owners[1 - i]!!.uniqueMember("item", invoke = false))
                    } else {
                        nested.countDown()
                        check(nested.await(5, TimeUnit.SECONDS))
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
                pool.submit<Any?> { checkedPublication { owner!!.uniqueMember("item", false) } }
            }
            for (i in owners.indices) {
                assertSame(references[i], attempts[i].awaitPublication(15))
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
