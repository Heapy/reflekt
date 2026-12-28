package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.isOmitted
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.model.*
import io.heapy.reflekt.model.ClassOperation.*
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.resolution.resolveCallable
import io.heapy.reflekt.selection.Unavailable
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.test.*

class ResolutionMatrixTest {
    private interface Marker
    private class Plain : Marker
    private object Singleton
    private enum class Choice { ONE }
    private class Item(val amount: Int = 7) {
        constructor(value: String) : this(value.length)
    }
    private class Row(val a: Int, val b: Int, val c: Int, val d: Int, val e: Int)

    private fun entry(
        type: KClass<*> = Item::class, flags: Int = CLASS_FINAL, initialize: MetadataBuilder.() -> Unit = {},
    ) = TypeEntry(type, emptyList(), emptyList(), null, ClassModifiers(flags), null, initialize)

    @Test fun missingFactsDifferFromKnownEmptyCollectionsAndAbsentCompanions() {
        val unknown = entry()
        val complete = entry { plainClass(Item::class) }
        val facts = mapOf(
            ANNOTATIONS to emptyList<Annotation>(), TYPE_PARAMETERS to emptyList<KTypeParameter>(),
            NESTED_CLASSES to emptyList<KClass<*>>(), SEALED_SUBCLASSES to emptyList<KClass<*>>(),
            SUPERTYPES to listOf(typeOf<Any>()), ALL_SUPERTYPES to listOf(typeOf<Any>()),
            SUPERCLASSES to listOf(Any::class), ALL_SUPERCLASSES to listOf(Any::class),
            STAR_PROJECTED_TYPE to typeOf<Item>(), COMPANION_OBJECT to null, COMPANION_OBJECT_INSTANCE to null,
        )
        for ((operation, expected) in facts) {
            assertSame(Unavailable, unknown.resolve(operation), operation.name)
            assertEquals(expected, complete.resolve(operation), operation.name)
        }
        assertSame(Unavailable, entry { companionObject(Singleton::class) }.resolve(COMPANION_OBJECT_INSTANCE))
    }

    @Test fun implicitAnyRemainsVisibleToTheStandardAdapter() {
        val parents = listOf(typeOf<Marker>(), typeOf<Any>())
        val classes = listOf(Marker::class, Any::class)
        val type = entry(Plain::class, CLASS_FINAL or CLASS_IMPLICIT_ANY) {
            supertypes(parents)
            allSupertypes(parents.map { listOf(it) })
            superclasses(classes)
            allSuperclasses(classes)
        }
        assertTrue(type.has(CLASS_IMPLICIT_ANY))
        assertEquals(true, type.resolve(IS_FINAL))
        assertEquals(false, type.resolve(IS_ABSTRACT))
        assertEquals(parents, type.resolve(SUPERTYPES))
        assertEquals(parents, type.resolve(ALL_SUPERTYPES))
        assertEquals(classes, type.resolve(SUPERCLASSES))
        assertEquals(classes, type.resolve(ALL_SUPERCLASSES))
    }

    @Test fun staticSelectorsNeedEnumMetadataAndOnlyObjectInstanceLoadsTheObject() {
        var loads = 0
        val singleton = TypeEntry(Singleton::class, emptyList(), emptyList(), { loads++; Singleton },
            ClassModifiers(CLASS_OBJECT), null) { error("Object query loaded member metadata") }
        val choice = entry(Choice::class, CLASS_ENUM)
        for (operation in listOf(STATIC_FUNCTIONS, STATIC_PROPERTIES)) {
            assertSame(Unavailable, choice.resolve(operation))
            assertEquals(emptyList<Any>(), singleton.resolve(operation))
        }
        assertEquals(KVisibility.PUBLIC, singleton.resolve(VISIBILITY))
        assertNull(choice.resolve(OBJECT_INSTANCE))
        assertEquals(0, loads)
        assertSame(Singleton, singleton.resolve(OBJECT_INSTANCE))
        assertEquals(1, loads)
    }

    @Test fun creationRequiresOneAccessibleCandidateWithEveryArgumentOptional() {
        val primary: KFunction1<Int, Item> = ::Item
        val secondary: KFunction1<String, Item> = ::Item
        var calls = 0
        fun constructors(visibility: Int) = entry {
            add(secondary, typeOf<(String) -> Item>(), FUNCTION_CONSTRUCTOR, emptyList()) { error("Required argument") }
            parameter("value", PARAMETER_VALUE, emptyList())
            add(primary, typeOf<(Int) -> Item>(), visibility or FUNCTION_CONSTRUCTOR or FUNCTION_PRIMARY, emptyList()) {
                calls++
                if (isOmitted(it[0])) Item() else Item(it[0] as Int)
            }
            parameter("amount", PARAMETER_VALUE or PARAMETER_OPTIONAL, emptyList())
            complete(COMPLETE_CONSTRUCTORS)
        }
        assertSame(Unavailable, entry().resolve(CREATE_INSTANCE))
        assertFailsWith<IllegalArgumentException> { entry { complete(COMPLETE_CONSTRUCTORS) }.resolve(CREATE_INSTANCE) }
        assertFailsWith<IllegalAccessException> { constructors(FUNCTION_PRIVATE).resolve(CREATE_INSTANCE) }
        val public = constructors(FUNCTION_PUBLIC)
        assertNull(public.constructors.single)
        assertSame(primary, public.resolve(PRIMARY_CONSTRUCTOR))
        assertEquals(listOf(secondary, primary), public.resolve(CONSTRUCTORS))
        assertEquals(0, calls)
        assertEquals(7, assertIs<Item>(public.resolve(CREATE_INSTANCE)).amount)
        assertEquals(1, calls)
    }

    @Test fun resolvingTheFifthCanonicalPropertyPreservesTheFirstFour() {
        val properties = listOf(Row::a, Row::b, Row::c, Row::d, Row::e)
        val index = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Row::class, "", "", null, CLASS_FINAL, null) { builder ->
                    for (property in properties) {
                        builder.add(property, typeOf<(Row) -> Int>(), FUNCTION_PUBLIC, emptyList()) { property(it[0] as Row) }
                        builder.plainParameter(null, PARAMETER_INSTANCE)
                    }
                }
            }
        }))
        val row = Row(1, 2, 3, 4, 5)
        val references = properties.map { it as CallableReference }
        val targets = references.map { assertNotNull(index.resolveCallable(it)) }
        for ((i, reference) in references.withIndex()) {
            assertSame<KFunction<*>>(targets[i], assertNotNull(index.calls[reference]))
            assertEquals(i + 1, index.resolveCallable(reference)?.call(row))
        }
    }
}
