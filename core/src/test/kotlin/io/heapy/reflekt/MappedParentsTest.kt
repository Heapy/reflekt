package io.heapy.reflekt

import io.heapy.reflekt.types.isKotlinSubclass
import java.lang.constant.Constable
import java.lang.constant.ConstantDesc
import java.lang.constant.ClassDesc
import kotlin.reflect.*
import kotlin.test.*

class MappedParentsTest {
    private class Node(val name: String, val log: MutableList<String>) : KClass<String> by String::class {
        val parents = mutableListOf<KClass<*>>()
        override val supertypes: List<KType> get() {
            log += name
            return parents.map { parent ->
                object : KType by typeOf<String>() {
                    override val classifier: KClassifier get() = parent.also { log += "edge" }
                }
            }
        }
        override fun hashCode() = name.hashCode().also { log += "#$name" }
        override fun equals(other: Any?) = (this === other).also { log += "=$name" }
    }

    @Test fun customClassesFollowTheirOwnParentsInDeclarationOrder() {
        val calls = mutableListOf<String>()
        val source = Node("child", calls)
        val left = Node("left", calls)
        val right = Node("right", calls)
        source.parents += listOf(left, right)
        left.parents += listOf(source, String::class)
        right.parents += left
        assertTrue(isKotlinSubclass(source, source))
        assertEquals(listOf("=child"), calls)
        calls.clear()
        assertTrue(isKotlinSubclass(source, left))
        assertEquals(
            listOf("=child", "#child", "=child", "child", "edge", "edge", "#left", "=left", "#right", "=right"),
            calls,
        )
        fun visited() = calls.filter { it in listOf("child", "left", "right") }
        calls.clear()
        assertTrue(isKotlinSubclass(source, CharSequence::class))
        assertEquals(listOf("child", "left"), visited())
        calls.clear()
        assertFalse(isKotlinSubclass(source, Number::class))
        assertEquals(listOf("child", "left", "right"), visited())
        assertFalse(isKotlinSubclass(source, Node("unknown", calls)))
        calls.clear()
        assertFalse(isKotlinSubclass(String::class, left))
        assertTrue(calls.isEmpty())
    }

    private enum class Plain : Runnable {
        ITEM;
        override fun run() = Unit
    }

    private enum class Independent : Runnable, Constable {
        ITEM;
        override fun run() = Unit
    }

    @Test fun interfacesAddedToMappedJavaTypesDoNotChangeKotlinDeclarations() {
        for (target in listOf(Constable::class, ConstantDesc::class)) {
            for (child in listOf(String::class, Int::class, Long::class, Double::class)) {
                assertTrue(target.java.isAssignableFrom(child.javaObjectType))
                assertFalse(isKotlinSubclass(child, target), "$child -> $target")
            }
        }
        assertFalse(isKotlinSubclass(Plain::class, Constable::class))
        assertFalse(isKotlinSubclass(Enum::class, Constable::class))
        assertTrue(isKotlinSubclass(Independent::class, Constable::class))
        assertTrue(isKotlinSubclass(ClassDesc::class, ConstantDesc::class))
        assertTrue(isKotlinSubclass(Plain::class, Runnable::class))
        assertFalse(isKotlinSubclass(Plain::class, ConstantDesc::class))
    }

    @Test fun arraySubclassesUseKotlinComponentIdentity() {
        assertTrue(isKotlinSubclass(Array<String>::class, Array<String>::class))
        assertFalse(isKotlinSubclass(Array<String>::class, Array<Any>::class))
        assertFalse(isKotlinSubclass(IntArray::class, LongArray::class))
        assertTrue(isKotlinSubclass(IntArray::class, Any::class))
    }
}
