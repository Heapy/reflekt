package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.generation.REGISTRATION_LIMIT
import io.heapy.reflekt.plugin.generation.batchEnd
import io.heapy.reflekt.plugin.generation.forEachBatch
import kotlin.test.*

class MetadataBatchesTest {
    @Test fun anInvalidBoundaryFailsBeforeEmittingAnotherHelper() {
        for (invalid in listOf(-1, 0, 2, 5)) {
            val emitted = mutableListOf<IntRange>()
            val failure = assertFailsWith<IllegalStateException> {
                forEachBatch(4, { if (it == 0) 2 else invalid }) { start, end ->
                    if (emitted.isNotEmpty()) fail("Emitted invalid range [$start, $end)")
                    emitted += start until end
                }
            }
            assertContains(failure.message.orEmpty(), "[2, $invalid)")
            assertEquals(listOf(0..1), emitted)
        }
    }

    @Test fun eachRowIsEmittedOnceAcrossAnOversizedMiddleRow() {
        val rows = listOf(1, REGISTRATION_LIMIT + 1, 4, 3)
        val emitted = mutableListOf<IntRange>()
        forEachBatch(rows.size, { start -> rows.batchEnd(start) { it } }) { start, end ->
            emitted += start until end
        }
        assertEquals(listOf(0..0, 1..1, 2..3), emitted)
        forEachBatch(0, { fail("Empty input") }) { _, _ -> fail("Unexpected helper") }
    }

    @Test fun anOversizedFirstRowMustAdvanceEvenWhenTheFollowingCostWouldOverflow() {
        for (next in listOf(1, REGISTRATION_LIMIT + 2, Int.MAX_VALUE)) {
            val rows = listOf(4, Int.MAX_VALUE, next, 2)
            val read = mutableListOf<Int>()
            assertEquals(2, rows.batchEnd(1) { read += it; it })
            assertEquals(listOf(Int.MAX_VALUE), read)
        }
    }

    @Test fun exactBudgetAndRowCountAreIndependentBounds() {
        val rows = listOf(3, REGISTRATION_LIMIT, 0, 1)
        assertEquals(3, rows.batchEnd(1, Int.MAX_VALUE) { it })
        assertEquals(2, rows.batchEnd(1, 1) { it })
        assertEquals(3, rows.batchEnd(1) { it })
        assertEquals(4, rows.batchEnd(3) { it })
        assertEquals(4, rows.batchEnd(4) { error("Past the last row") })
    }

    @Test fun malformedRangesCannotRepeatTheSameBatch() {
        val rows = listOf(1, 2)
        for ((start, limit) in listOf(0 to 0, 1 to -1, -1 to 10, 3 to 10)) {
            assertFailsWith<IllegalArgumentException> { rows.batchEnd(start, limit) { it } }
        }
    }
}
