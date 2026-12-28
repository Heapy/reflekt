package io.heapy.reflekt

import io.heapy.reflekt.types.isKotlinSubclass
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.condition.EnabledForJreRange
import org.junit.jupiter.api.condition.JRE

@EnabledForJreRange(min = JRE.JAVA_21)
class SequencedCollectionTest {
    private class ListChild : ArrayList<Int>()
    private class DequeChild : java.util.LinkedList<Int>()

    @Test fun onlyAnIndependentAncestorCanExposeTheNewJavaInterface() {
        // List gained this supertype in JDK 21. Kotlin's mapped List did not.
        val sequenced = Class.forName("java.util.SequencedCollection").kotlin
        for (source in listOf(List::class, ArrayList::class, ArrayDeque::class, ListChild::class)) {
            assertTrue(sequenced.java.isAssignableFrom(source.java))
            assertFalse(isKotlinSubclass(source, sequenced), source.toString())
        }
        for (source in listOf(java.util.Deque::class, java.util.LinkedList::class, DequeChild::class, LinkedHashSet::class)) {
            assertTrue(isKotlinSubclass(source, sequenced), source.toString())
        }
    }
}
