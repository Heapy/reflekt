package io.heapy.reflekt

import io.heapy.reflekt.index.SuperclassPosition
import kotlin.test.*

class SuperclassPositionTest {
    private interface First
    private interface Second
    private open class Base<T>
    private class Between : First, Base<Second>(), Second
    private class Bounded<T : Base<First>> : First, Second, Base<T>()
    private class InterfaceOnly : First, Second
    private class Explicit : First, Any(), Second
    private abstract class Numeric<T, U, V> : First, Number(), Second
    private class Problem : First, Second, Throwable()
    private enum class Kind : First { ENTRY }

    @Test fun onlyDirectClassifiersCountTowardsThePosition() {
        // Base already appears in the bound before either direct interface.
        assertEquals(2, SuperclassPosition[Bounded::class.java])
        assertEquals(1, SuperclassPosition[Between::class.java])
        assertEquals(2, SuperclassPosition[InterfaceOnly::class.java])
        assertEquals(0, SuperclassPosition[First::class.java])
        assertEquals(0, SuperclassPosition[java.util.AbstractList::class.java])
    }

    @Test fun explicitBuiltinsCanAppearOnEitherSideOfAnInterface() {
        assertEquals(1, SuperclassPosition[Explicit::class.java])
        assertEquals(1, SuperclassPosition[Numeric::class.java])
        assertEquals(2, SuperclassPosition[Problem::class.java])
        assertEquals(1, SuperclassPosition[Kind::class.java])
    }

    @Test fun splitStringsPreserveTheSameTableAndMessageBounds() {
        val metadata = Between::class.java.getAnnotation(Metadata::class.java)
        val data = metadata.data1.joinToString("")
        for (split in 1 until data.length) {
            val chunks = arrayOf(data.substring(0, split), data.substring(split))
            val parts = Metadata(data1 = chunks, data2 = metadata.data2)
            assertEquals(1, SuperclassPosition.read(parts, Base::class.java))
        }
        assertNull(SuperclassPosition.read(metadata, String::class.java))
    }

    @Test fun unknownAndTruncatedHeadersCannotSupplyAnOrder() {
        val type = Base::class.java
        val metadata = Between::class.java.getAnnotation(Metadata::class.java)
        assertNull(SuperclassPosition.read(Metadata(kind = 2, data1 = metadata.data1, data2 = metadata.data2), type))
        assertNull(SuperclassPosition.read(Metadata(data1 = metadata.data1), type))
        assertNull(SuperclassPosition.read(Metadata(), type))
        val bad = listOf(
            "old encoding", "\u0000", "\u0000\u0006x", "\u0000\u0000\u000b", "\u0000\u0000\u0000",
            "\u0000\u0000\u0032\u0001\u0030\u0000", // truncated class_name
            "\u0000\u0000\u0032\u0000", // no classifier
            "\u0000\u0080\u0080\u0080\u0080\u0008", "\u0000\u0100",
        )
        for (data in bad) {
            val broken = Metadata(data1 = arrayOf(data), data2 = arrayOf("L" + type.name.replace('.', '/') + ";"))
            assertNull(SuperclassPosition.read(broken, type))
        }
    }
}
