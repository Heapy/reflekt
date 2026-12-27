package io.heapy.reflekt

import io.heapy.reflekt.access.grant
import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.ClassModifiers
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.Completeness
import io.heapy.reflekt.model.FunctionModifiers
import io.heapy.reflekt.model.ParameterModifiers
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
        TypeEntry(Record::class, emptyList(), emptyList(), null, ClassModifiers(ClassModifiers.FINAL), null, metadata)

    @Test fun anAbsentValueIsDifferentFromAnIncompleteIndex() {
        val known = record {
            complete(Completeness.PRIMARY or Completeness.COMPANION or Completeness.CONSTRUCTORS)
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
        val entry = TypeEntry(Record::class, emptyList(), emptyList(), null, ClassModifiers(ClassModifiers.FINAL),
            { it.complete(Completeness.CONSTRUCTORS) }, { error("Eagerly initialized unrelated metadata") })
        assertTrue(entry.resolve(ClassOperation.IS_FINAL) as Boolean)
        assertEquals(emptyList<Any>(), entry.resolve(ClassOperation.CONSTRUCTORS))
    }

    @Test fun aMixedTableSharesOnlyPublicHandlesAcrossConcurrentQueries() {
        val entry = record {
            add(Record::id, typeOf<(Record) -> Int>(), FunctionModifiers.PUBLIC, emptyList()) { (it[0] as Record).id }
            parameter(null, ParameterModifiers.INSTANCE, emptyList())
            add(Record::secret, typeOf<(Record) -> Int>(), FunctionModifiers.PRIVATE, emptyList()) { (it[0] as Record).secret() }
            parameter(null, ParameterModifiers.INSTANCE, emptyList())
            complete(Completeness.FUNCTIONS or Completeness.PROPERTIES)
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
            assertNull(entry.members.byName["secret"])
            assertSame(results.first().first(), entry.members.byName.getValue("id")!!.reference)
        } finally {
            workers.shutdownNow()
        }
    }
}
