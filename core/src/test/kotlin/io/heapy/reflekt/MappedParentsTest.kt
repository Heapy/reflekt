package io.heapy.reflekt

import io.heapy.reflekt.types.isKotlinSubclass
import java.lang.constant.Constable
import java.lang.constant.ConstantDesc
import java.lang.constant.ClassDesc
import kotlin.test.*

class MappedParentsTest {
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
