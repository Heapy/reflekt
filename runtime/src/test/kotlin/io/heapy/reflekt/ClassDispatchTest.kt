package io.heapy.reflekt

import io.heapy.reflekt.model.CLASS_COMPANION
import io.heapy.reflekt.model.CLASS_FINAL
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.runtime.*
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.*
import kotlin.test.*

class ClassDispatchTest {
    class Item(val label: String) {
        fun read() = label
    }

    private annotation class Mark(val id: Int)

    @Test fun invalidTypeArgumentsAreRejectedBeforeTouchingAnnotations() {
        val trace = mutableListOf<String>()
        val custom = object : KClass<Item> by Item::class {
            override val typeParameters get() = emptyList<KTypeParameter>().also { trace += "parameters" }
        }
        val arguments = object : AbstractList<KTypeProjection>() {
            override val size get() = 1.also { trace += "arguments" }
            override fun get(index: Int): KTypeProjection = error("Unexpected argument")
        }
        val annotations = object : AbstractList<Annotation>() {
            override val size get(): Int = error("Unexpected annotation count")
            override fun get(index: Int): Annotation = error("Unexpected annotation")
        }
        for (classifier in listOf(Item::class, custom)) {
            trace.clear()
            val failure = assertFailsWith<IllegalArgumentException> {
                indexedCreateType(classifier, arguments, annotations = annotations)
            }
            assertEquals("Class declares 0 type parameters, but 1 were provided.", failure.message)
            val expected = if (classifier === custom) listOf("parameters", "arguments") else listOf("arguments")
            assertEquals(expected, trace)
        }
    }

    private open class Mirror : KClass<Item> by Item::class {
        override fun hashCode(): Int = error("Unexpected hash")
        override fun equals(other: Any?): Boolean = error("Unexpected equality")
        override val qualifiedName: String get() = error("Unexpected name")
        override val isFinal = false
        override val annotations = listOf(Mark(2), Mark(1))
        val failure = IllegalArgumentException("getter")
        override val visibility: KVisibility get() = throw failure
        var reads = 0
        val method = object : KCallable<String> by Item::read {
            override fun call(vararg args: Any?) = "member"
        }
        val factory = object : KFunction<Item> by ::Item {
            override fun call(vararg args: Any?) = Item("constructor")
        }
        val methods = listOf(method)
        val factories = listOf(factory)
        override val members: Collection<KCallable<*>> get() = methods.also { reads++ }
        override val constructors get() = factories.also { reads++ }
    }

    private class WithJavaToken : Mirror(), ClassBasedDeclarationContainer {
        override val jClass: Class<*> get() = error("Unexpected Java token")
    }

    @Test fun customClassesOwnTheirPropertiesEvenWithAJavaToken() {
        for (type in listOf(Mirror(), WithJavaToken())) {
            assertFalse(indexedClassFlag(type, CLASS_FINAL))
            assertSame(type.annotations, indexedAnnotations(type))
            assertEquals(2, indexedFindAnnotation<Mark>(type)?.id)
            assertEquals(type.annotations, indexedFindAnnotations<Mark>(type))
            assertSame(type.failure, assertFailsWith<IllegalArgumentException> {
                indexedClassValue(type, ClassOperation.VISIBILITY)
            })
        }
    }

    @Test fun fusedLookupsReadEachCollectionOnceAndInvokeTheSelectedHandle() {
        for (type in listOf(Mirror(), WithJavaToken())) {
            assertSame(type.methods, indexedClassValue(type, ClassOperation.MEMBERS))
            assertSame(type.factories, indexedConstructors(type))
            assertSame(type.method, indexedSingleMember(type, "read"))
            assertSame(type.factory, indexedSingleConstructor(type))
            assertEquals("member", indexedMemberTarget(type, "read").call())
            assertEquals("constructor", (indexedConstructorTarget(type).call() as Item).label)
            assertEquals(6, type.reads)
        }
    }

    @Test fun functionQueriesPreserveOrderDuplicatesAndReferences() {
        val type = object : Mirror() {
            override val members get() = listOf<KCallable<*>>(method, factory, Item::label, Item::read, factory)
                .also { reads++ }
        }
        val functions = (indexedClassValue(type, ClassOperation.FUNCTIONS) as Collection<*>).toList()
        assertEquals(1, type.reads)
        assertEquals(3, functions.size)
        assertSame(type.factory, functions[0])
        assertEquals("read", (functions[1] as KFunction<*>).name)
        assertSame(type.factory, functions[2])
    }

    @Test fun jvmTypesNeedNoMetadataToExcludeACompanion() {
        val types = listOf(
            Boolean::class, Int::class.javaObjectType.kotlin, IntArray::class, Array<Item>::class,
            String::class, java.util.Map.Entry::class, java.time.Period::class,
        )
        for (type in types) {
            assertFalse(indexedClassFlag(type, CLASS_COMPANION))
            assertEquals(false, indexedClassValue(type, ClassOperation.IS_COMPANION))
        }
        val custom = object : KClass<String> by String::class, ClassBasedDeclarationContainer {
            override val jClass get() = String::class.java
            override val isCompanion get() = true
        }
        assertTrue(indexedClassFlag(custom, CLASS_COMPANION))
        assertEquals(true, indexedClassValue(custom, ClassOperation.IS_COMPANION))
    }

    @Test fun companionLookupStopsAtTheFirstMatchAndDefersTheInstance() {
        val instance = Item("selected")
        val selected = object : Mirror() {
            override val isCompanion get() = true
            override val objectInstance get() = instance.also { reads++ }
        }
        val unexpected = object : Mirror() {
            override val isCompanion: Boolean get() = error("Read after match")
        }
        val type = object : Mirror() {
            override val nestedClasses get() = listOf(selected, unexpected).also { reads++ }
        }
        assertSame(selected, indexedClassValue(type, ClassOperation.COMPANION_OBJECT))
        assertEquals(0, selected.reads)
        assertSame(instance, indexedClassValue(type, ClassOperation.COMPANION_OBJECT_INSTANCE))
        assertEquals(1, selected.reads)
        assertEquals(2, type.reads)
    }

    @Test fun instanceCreationUsesTheUniqueOptionalConstructor() {
        val trace = mutableListOf<String>()
        val make = object : KFunction<Item> by ::Item {
            override val parameters get() = emptyList<KParameter>().also { trace += "parameters" }
            override fun callBy(args: Map<KParameter, Any?>): Item {
                trace += "callBy(${args.size})"
                return Item("selected")
            }
        }
        val type = object : Mirror() {
            var count = 1
            override fun toString() = "custom"
            override val constructors get() = List(count) { make }.also { reads++ }
        }
        assertEquals("selected", (indexedClassValue(type, ClassOperation.CREATE_INSTANCE) as Item).label)
        assertEquals(listOf("parameters", "callBy(0)"), trace)
        trace.clear()
        type.count = 3
        val error = assertFailsWith<IllegalArgumentException> { indexedClassValue(type, ClassOperation.CREATE_INSTANCE) }
        assertEquals("Class should have a single no-arg constructor: custom", error.message)
        assertEquals(listOf("parameters", "parameters"), trace)
        assertEquals(2, type.reads)
    }
}
