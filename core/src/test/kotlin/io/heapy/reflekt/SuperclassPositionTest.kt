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

    private fun declared(type: Class<*>, position: Int) {
        val metadata = assertNotNull(type.getAnnotation(Metadata::class.java))
        assertEquals(position, SuperclassPosition.read(metadata, type.superclass), type.name)
        assertEquals(position, SuperclassPosition[type])
    }

    @Test fun onlyDirectClassifiersCountTowardsThePosition() {
        // Base already appears in the bound before either direct interface.
        declared(Bounded::class.java, 2)
        declared(Between::class.java, 1)
        assertEquals(2, SuperclassPosition[InterfaceOnly::class.java])
        assertEquals(0, SuperclassPosition[First::class.java])
        assertEquals(0, SuperclassPosition[java.util.AbstractList::class.java])
    }

    @Test fun explicitBuiltinsCanAppearOnEitherSideOfAnInterface() {
        declared(Explicit::class.java, 1)
        declared(Numeric::class.java, 1)
        declared(Problem::class.java, 2)
        declared(Kind::class.java, 1)
    }

    private fun bytes(vararg values: Int) = values.map { it.toChar() }.joinToString("")

    @Test fun explicitJvmNamesDoNotNeedAPredefinedStringRecord() {
        val names = arrayOf("Ljava/lang/Runnable;", "Ljava/lang/Number;")
        val data = bytes(0, 0, 50, 2, 48, 0, 50, 2, 48, 1)
        val metadata = Metadata(data1 = arrayOf(data), data2 = names)
        assertEquals(1, SuperclassPosition.read(metadata, Number::class.java))
        assertNull(SuperclassPosition.read(metadata, Throwable::class.java))
    }

    @Test fun stringTableRangeSumsMustFitWithoutWrapping() {
        // A compressed range does not allocate entries. Exactly Int.MAX_VALUE
        // names fit, but even a single preceding record would overflow the sum.
        val range = bytes(10, 6, 8, 255, 255, 255, 255, 7)
        fun position(table: String): Int? {
            val data = bytes(0, table.length) + table + bytes(50, 2, 48, 0)
            val metadata = Metadata(data1 = arrayOf(data), data2 = arrayOf("Ljava/lang/Number;"))
            return SuperclassPosition.read(metadata, Number::class.java)
        }
        assertEquals(0, position(range))
        assertNull(position(bytes(10, 0) + range))
        assertNull(position(range + bytes(10, 0)))
    }

    @Test fun wideStringTablesAndClassifiersUseTheEntireVarint() {
        // 32 records of eight names. Both the table length (128 bytes) and
        // the class_name at the last slot need two bytes in the message.
        val table = bytes(10, 2, 8, 8).repeat(32)
        val data = bytes(0, 128, 1) + table + bytes(50, 2, 48, 1, 50, 3, 48, 255, 1)
        val names = Array(256) { "item$it" }
        names[1] = "Ljava/lang/Runnable;"
        names[255] = "Ljava/util/ArrayList;"
        val metadata = Metadata(data1 = arrayOf(data), data2 = names)
        assertEquals(1, SuperclassPosition.read(metadata, java.util.ArrayList::class.java))
    }

    @Test fun invalidRecordLengthsCannotPromoteAValidLookingClassifier() {
        val names = arrayOf("Ljava/lang/Number;")
        for (frame in listOf(
            bytes(0, 256, 0, 50, 2, 48, 0), // not a byte, even though its low bits encode zero
            bytes(0, 0, 50, 3, 48, 0), // claims a byte beyond the class
            bytes(0, 0, 0, 0, 50, 2, 48, 0), // field zero
            bytes(0, 4, 10, 2, 8, 0, 50, 2, 48, 0), // empty string table range
            bytes(0, 4, 10, 4, 16, 4, 50, 2, 48, 0), // record crosses into class
        )) {
            val metadata = Metadata(data1 = arrayOf(frame), data2 = names)
            assertNull(SuperclassPosition.read(metadata, Number::class.java))
        }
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
        val alternate = "\uffff" + metadata.data1.single().drop(1)
        assertNull(SuperclassPosition.read(Metadata(data1 = arrayOf(alternate), data2 = metadata.data2), type))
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
