package io.heapy.reflekt

import io.heapy.reflekt.index.TypeEntry
import io.heapy.reflekt.metadata.immutableCopy
import io.heapy.reflekt.metadata.projectArguments
import io.heapy.reflekt.metadata.snapshot
import io.heapy.reflekt.model.ClassModifiers
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.stored
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.selection.Unavailable
import kotlin.reflect.*
import kotlin.test.*

class MetadataProjectionTest {
    @Test fun storedFactsKeepUnknownNullAndEmptyDistinct() {
        val owner = MetadataProjectionTest::class
        val unknown = TypeEntry(owner, emptyList(), emptyList(), null, ClassModifiers(0), null) {}
        val plain = TypeEntry(owner, emptyList(), emptyList(), null, ClassModifiers(0), null) { it.plainClass(owner) }
        assertSame(Unavailable, unknown.resolve(ClassOperation.COMPANION_OBJECT_INSTANCE))
        assertNull(plain.resolve(ClassOperation.COMPANION_OBJECT_INSTANCE))
        for (operation in ClassOperation.entries.filter { it.stored }) {
            assertSame(Unavailable, unknown.resolve(operation), operation.name)
            val expected: Any? = when (operation) {
                ClassOperation.COMPANION_OBJECT -> null
                ClassOperation.SUPERTYPES, ClassOperation.ALL_SUPERTYPES -> listOf(typeOf<Any>())
                ClassOperation.SUPERCLASSES, ClassOperation.ALL_SUPERCLASSES -> listOf(Any::class)
                ClassOperation.STAR_PROJECTED_TYPE -> typeOf<MetadataProjectionTest>()
                else -> emptyList<Any>()
            }
            assertEquals(expected, plain.resolve(operation), operation.name)
        }
    }

    private class WithCompanion { companion object }

    @Test fun theCompanionClassDoesNotRequireAnInstanceProvider() {
        val known = WithCompanion.Companion::class
        val owner = TypeEntry(WithCompanion::class, emptyList(), emptyList(), null, ClassModifiers(0), null) {
            it.companionObject(known)
        }
        assertEquals(known, owner.resolve(ClassOperation.COMPANION_OBJECT))
        assertSame(Unavailable, owner.resolve(ClassOperation.COMPANION_OBJECT_INSTANCE))
    }

    @Test fun snapshotsKeepNullableEntriesInOrderAndDetachFromTheirBuilders() {
        val keys = listOf(null, "BB", "Aa")
        val values = listOf(null, 2, 1)
        for (size in 0..keys.size) {
            val source = keys.take(size).toMutableList()
            val rows = source.zip(values).toMap(linkedMapOf())
            val copy = source.immutableCopy()
            val frozen = rows.snapshot()
            source.clear()
            rows.clear()
            assertEquals(keys.take(size), copy)
            assertEquals(keys.take(size), frozen.keys.toList())
            assertEquals(values.take(size), frozen.values.toList())
            if (size > 0) {
                assertFailsWith<UnsupportedOperationException> { (copy as MutableList).add("extra") }
                assertFailsWith<UnsupportedOperationException> { (frozen as MutableMap)["extra"] = 0 }
            }
        }
    }

    @Test fun nestedSnapshotsTransformEachValueOnceAndFreezeCollidingKeys() {
        val source = linkedMapOf("BB" to mutableListOf(1), "Aa" to mutableListOf(2, 3))
        val calls = mutableListOf<Int>()
        val result = source.snapshot { values ->
            calls.add(values.first())
            values.immutableCopy()
        }
        source.values.forEach { it.clear() }
        source.clear()
        assertEquals(listOf(1, 2), calls)
        assertEquals(listOf("BB", "Aa"), result.keys.toList())
        assertEquals(listOf(listOf(1), listOf(2, 3)), result.values.toList())
        val exposed = result as MutableMap
        assertFailsWith<UnsupportedOperationException> { exposed.entries.first().setValue(emptyList()) }
        assertFailsWith<UnsupportedOperationException> { exposed.clear() }
    }

    @Test fun anUnrepresentableProjectionStopsAtTheFirstUnknownClassifier() {
        var reads = 0
        val unknown = object : KType by typeOf<Unit>() {
            override val classifier: KClassifier? get() = null
        }
        val unexpected = object : KType by typeOf<Unit>() {
            override val classifier: KClassifier get() = error("visited too far")
        }
        val token = object : KType by typeOf<Unit>() {
            override val arguments: List<KTypeProjection> get() {
                reads++
                return listOf(KTypeProjection.STAR, KTypeProjection.invariant(unknown), KTypeProjection.invariant(unexpected))
            }
        }
        assertNull(token.projectArguments(emptyMap()))
        assertEquals(1, reads)
    }
}
