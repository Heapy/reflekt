package io.heapy.reflekt

import io.heapy.reflekt.model.*
import io.heapy.reflekt.access.grant
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.resolution.*
import io.heapy.reflekt.selection.Unavailable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.reflect.*
import kotlin.test.*

class ResolverTest {
    class Record(val id: Int) {
        fun secret() = id
    }

    private fun record(metadata: MetadataBuilder.() -> Unit = {}) =
        TypeEntry(Record::class, emptyList(), emptyList(), null, ClassModifiers(CLASS_FINAL), null, metadata)

    class Owner<T> {
        inner class Inner
    }

    @Test fun anInnerConstructorAlwaysNeedsItsOwnerEvenWhenItsTableIsIncomplete() {
        val inner = TypeEntry(
            Owner.Inner::class, emptyList(), emptyList(), null,
            ClassModifiers(CLASS_CONCRETE or CLASS_INNER), null, { error("Unrelated member table") },
        )
        assertFailsWith<IllegalArgumentException> { inner.resolve(ClassOperation.CREATE_INSTANCE) }
        assertSame(Unavailable, record().resolve(ClassOperation.CREATE_INSTANCE))
    }

    @Test fun blockedConstructionNeverLoadsAnInvokerOrRunsDefaults() {
        fun create(bits: Int) = TypeEntry(
            Record::class, emptyList(), emptyList(), null, ClassModifiers(bits),
            { error("No abstract invoker") }, { error("Unrelated member table") },
        ).resolve(ClassOperation.CREATE_INSTANCE)

        for (owner in listOf(CLASS_ABSTRACT, CLASS_SEALED)) {
            assertFailsWith<IllegalArgumentException> { create(owner) }
            assertFailsWith<IllegalAccessException> { create(owner or CLASS_INACCESSIBLE_CREATOR) }
            assertFailsWith<InstantiationException> { create(owner or CLASS_ABSTRACT_CREATOR) }
        }
    }

    @Test fun anAbsentValueIsDifferentFromAnIncompleteIndex() {
        val known = record {
            complete(COMPLETE_PRIMARY or COMPLETE_COMPANION or COMPLETE_CONSTRUCTORS)
        }
        val unknown = record()
        for (operation in listOf(ClassOperation.COMPANION_OBJECT, ClassOperation.PRIMARY_CONSTRUCTOR)) {
            assertNull(known.resolve(operation))
            assertSame(Unavailable, unknown.resolve(operation))
        }
        assertEquals(emptyList<Any>(), known.resolve(ClassOperation.CONSTRUCTORS))
        assertSame(Unavailable, unknown.resolve(ClassOperation.CONSTRUCTORS))
    }

    @Test fun resolvingAClassFlagOrConstructorDoesNotLoadMembers() {
        val entry = TypeEntry(Record::class, emptyList(), emptyList(), null, ClassModifiers(CLASS_FINAL),
            { it.complete(COMPLETE_CONSTRUCTORS) }, { error("Eagerly initialized unrelated metadata") })
        assertTrue(entry.resolve(ClassOperation.IS_FINAL) as Boolean)
        assertEquals(emptyList<Any>(), entry.resolve(ClassOperation.CONSTRUCTORS))
    }

    @Test fun aMixedTableSharesOnlyPublicHandlesAcrossConcurrentQueries() {
        val entry = record {
            add(Record::id, typeOf<(Record) -> Int>(), FUNCTION_PUBLIC, emptyList()) { (it[0] as Record).id }
            parameter(null, PARAMETER_INSTANCE, emptyList())
            add(Record::secret, typeOf<(Record) -> Int>(), FUNCTION_PRIVATE, emptyList()) { (it[0] as Record).secret() }
            parameter(null, PARAMETER_INSTANCE, emptyList())
            complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
        }
        val ready = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(8)
        try {
            val tasks = List(32) {
                workers.submit<List<*>> {
                    ready.await()
                    entry.resolve(ClassOperation.MEMBERS) as List<*>
                }
            }
            ready.countDown()
            val results = tasks.map { it.get() }
            val first = results.first().last() as KFunction<*>
            val value = Record(7)
            assertFailsWith<IllegalAccessException> { first.call(value) }
            first.grant()!![first] = true
            assertEquals(7, first.call(value))
            for (list in results.drop(1)) {
                assertSame(results.first().first(), list.first())
                assertNotSame(first, list.last())
                assertFailsWith<IllegalAccessException> { (list.last() as KFunction<*>).call(value) }
            }
            assertSame(entry.resolve(ClassOperation.MEMBER_PROPERTIES), entry.resolve(ClassOperation.MEMBER_PROPERTIES))
            assertNull(entry.unique("secret"))
            assertSame(results.first().first(), entry.unique("id")!!.reference)
        } finally {
            workers.shutdownNow()
        }
    }
}
