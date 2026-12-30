package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.*
import io.heapy.reflekt.selection.Unavailable
import io.heapy.reflekt.types.isKotlinSubclass
import java.net.URL
import java.util.Enumeration
import kotlin.jvm.internal.CallableReference
import kotlin.reflect.*
import kotlin.test.*

internal class HeaderIndex(
    val policy: Int, val hidden: Boolean = false, val alternateOrder: Boolean = false,
) : HeaderClasses(IndexedHeaders::class.java.name) {
    override fun getResources(name: String): Enumeration<URL> =
        if (name == IndexFormat.SERVICE) parent.getResources("class-headers/$name") else super.getResources(name)

    val type = loadClass(IndexedHeaders.Subject::class.java.name).kotlin
    val entry get() = checkNotNull(indexedEntry(type))

    fun reference(name: String, bound: Boolean): KCallable<*> {
        val owner = loadClass(IndexedHeaders::class.java.name)
        return owner.getMethod(name, Boolean::class.javaPrimitiveType).invoke(null, bound) as KCallable<*>
    }

    fun property(bound: Boolean) = reference("property", bound) as KMutableProperty<*>
}

internal class IndexedHeaders : ReflektIndex {
    enum class RemoteValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "remote" } }
    enum class OtherValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "other" } }
    annotation class Remote(val value: RemoteValue = RemoteValue.YES)
    annotation class Other(val value: OtherValue = OtherValue.YES)
    @Remote interface FromBase
    @HeaderCases.Parent open class Service : FromBase
    @Other class Box<T>
    @HeaderCases.Parent open class Parent<T>
    class Chain : HeaderCases.Input<Box<*>, List<HeaderCases.Remote>>, Parent<HeaderCases.Root>(), HeaderCases.Right
    @HeaderCases.Local class Subject : HeaderCases.Left, Service(), HeaderCases.Right {
        @HeaderCases.Member companion object
        @Other class Sibling
        var text = "initial"
        fun ping() = "ok"
    }

    override fun formatVersion() = IndexFormat.VERSION
    override fun register(sink: IndexSink) {
        val loader = javaClass.classLoader as HeaderIndex
        sink.addType(Chain::class, "", "", null, loader.policy or CLASS_FINAL or CLASS_CONCRETE, null) { table ->
            val left = typeOf<HeaderCases.Input<Box<*>, List<HeaderCases.Remote>>>()
            val base = typeOf<Parent<HeaderCases.Root>>()
            val right = typeOf<HeaderCases.Right>()
            val edges = if (loader.alternateOrder) listOf(base, right, left) else listOf(left, base, right)
            table.superclasses(edges.map { it.classifier as KClass<*> })
            table.supertypes(edges)
        }
        sink.addType(Subject::class, "", "", null, loader.policy or CLASS_FINAL or CLASS_CONCRETE, null) { table ->
            with(table) {
                val parents = if (loader.alternateOrder) listOf(Service::class, HeaderCases.Left::class)
                    else listOf(HeaderCases.Left::class, Service::class)
                superclasses(parents + HeaderCases.Right::class)
                annotations(listOf(Deprecated("subject")))
                val children = listOf(Subject.Companion::class, Subject.Sibling::class)
                val nested = if (loader.alternateOrder) children.reversed() else children
                if (loader.hidden) nestedClassHeaders(nested, Subject.Companion::class)
                else {
                    nestedClasses(nested)
                    companionObject(Subject.Companion::class)
                }
                add(::Subject, typeOf<() -> Subject>(), FUNCTION_CONSTRUCTOR, emptyList()) { Subject() }
                add(Subject::ping, typeOf<(Subject) -> String>(), FUNCTION_PUBLIC, emptyList()) { (it[0] as Subject).ping() }
                plainParameter(null, PARAMETER_INSTANCE)
                add(Subject::text, typeOf<(Subject) -> String>(), FUNCTION_PUBLIC, emptyList()) { (it[0] as Subject).text }
                plainParameter(null, PARAMETER_INSTANCE)
                add(Subject::text, typeOf<(Subject, String) -> Unit>(), FUNCTION_SETTER or FUNCTION_SETTER_METHOD, emptyList()) {
                    (it[0] as Subject).text = it[1] as String
                }
                plainParameter(null, PARAMETER_INSTANCE)
                plainParameter("value", PARAMETER_VALUE)
                complete(COMPLETE_CONSTRUCTORS or COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
            }
        }
    }

    companion object {
        @JvmStatic fun property(bound: Boolean): KMutableProperty<*> = if (bound) Subject()::text else Subject::text
        @JvmStatic fun method(bound: Boolean): KFunction<*> = if (bound) Subject()::ping else Subject::ping
    }
}

class IndexedClassAnnotationTest {
    private val declaration = listOf("child", "base")
    private val descriptors = declaration + listOf("left", "right", "root", "remote")
    private val jvm = declaration + listOf("left", "root", "remote", "right")
    private val modern = CLASS_ANNOTATION_MASK or CLASS_JVM_MEMBER_DISPATCH

    @Test fun descriptorLookupFollowsEachIndexedEdgeBeforeProceedingToTheNextParent() {
        fun verify(alternate: Boolean, operation: ClassOperation, dispatch: Int, vararg expected: String) {
            val classes = HeaderIndex(CLASS_INTERFACE_ANNOTATIONS or dispatch, alternateOrder = alternate)
            val type = classes.loadClass(IndexedHeaders.Chain::class.java.name).kotlin
            val entry = assertNotNull(indexedEntry(type))
            assertTrue(classes.reads.isEmpty())
            entry.prepareQuery(operation)
            assertEquals(expected.toList(), classes.reads)
        }
        verify(false, ClassOperation.DECLARED_MEMBERS, 0, "left", "other", "remote", "root", "right")
        verify(true, ClassOperation.MEMBERS, 0, "root", "right", "left", "other", "remote")
        verify(false, ClassOperation.SUPERTYPES, 0, "left")
        verify(true, ClassOperation.SUPERTYPES, 0)
        verify(false, ClassOperation.DECLARED_MEMBERS, CLASS_JVM_MEMBER_DISPATCH)
        verify(true, ClassOperation.MEMBERS, CLASS_JVM_MEMBER_DISPATCH, "base", "right", "root", "left")
    }

    @Test fun anExcludedParentStillVisitsTheRawClassOfAStarProjectedArgument() {
        val classes = HeaderClasses(IndexedHeaders::class.java.name)
        val type = classes.loadClass(IndexedHeaders.Chain::class.java.name).kotlin
        assertNull(indexedEntry(type))
        prepareClassQuery(type, ClassOperation.MEMBERS, CLASS_ANNOTATION_LOOKUP or CLASS_INTERFACE_ANNOTATIONS)
        assertEquals(listOf("base", "left", "other", "remote", "root", "right"), classes.reads)
    }

    @Test fun lookupUsesTheIndexedParentOrderAndStopsAtTheClass() {
        for (operation in listOf(ClassOperation.SUPERTYPES, ClassOperation.SUPERCLASSES)) {
            val classes = HeaderIndex(modern)
            classes.entry.resolve(operation)
            assertEquals(declaration + "left", classes.reads)
        }
        val classes = HeaderIndex(modern)
        val left = classes.loadClass(HeaderCases.Left::class.java.name).kotlin
        assertTrue(isKotlinSubclass(classes.type, classes.type))
        assertTrue(classes.reads.isEmpty())
        assertTrue(isKotlinSubclass(classes.type, left))
        assertEquals(declaration + "left", classes.reads)
        assertFalse(isKotlinSubclass(classes.type, String::class))
        assertEquals(jvm, classes.reads)

        val ancestor = HeaderIndex(modern)
        val root = ancestor.loadClass(HeaderCases.Root::class.java.name).kotlin
        assertTrue(isKotlinSubclass(ancestor.type, root))
        assertEquals(declaration + listOf("left", "root"), ancestor.reads)
    }

    @Test fun companionLookupStopsBeforeUnusedNestedTypes() {
        for (operation in listOf(ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE)) {
            val classes = HeaderIndex(modern)
            classes.entry.resolve(operation)
            assertEquals(declaration + "nested", classes.reads)
        }
        val classes = HeaderIndex(CLASS_ANNOTATION_MASK)
        assertNotNull(classes.entry.uniqueMember("ping", invoke = false))
        assertEquals(descriptors + listOf("nested", "other"), classes.reads)
    }

    @Test fun publishedOrderControlsTraversalEvenWhenJvmEnumerationIsUnchanged() {
        // The JVM exposes the same superclass, interface list and nested classes
        // for either table. Only the index records which edge to follow first.
        for (alternate in listOf(false, true)) {
            val classes = HeaderIndex(modern, alternateOrder = alternate)
            classes.entry.resolve(ClassOperation.SUPERTYPES)
            val expected = if (alternate) declaration else declaration + "left"
            assertEquals(expected, classes.reads)
            val left = classes.loadClass(HeaderCases.Left::class.java.name).kotlin
            assertTrue(isKotlinSubclass(classes.type, left))
            assertEquals(if (alternate) declaration + "remote" else expected, classes.reads)

            val nested = HeaderIndex(modern, hidden = true, alternateOrder = alternate)
            assertSame(Unavailable, nested.entry.resolve(ClassOperation.COMPANION_OBJECT))
            val beforeCompanion = if (alternate) listOf("other", "nested") else listOf("nested")
            assertEquals(declaration + beforeCompanion, nested.reads)
        }
    }

    @Test fun headerTokensDoNotPublishAnIncompleteListOrAHiddenCompanion() {
        val classes = HeaderIndex(modern, hidden = true)
        val entry = classes.entry
        assertNull(entry.details.companionObject)
        assertNull(entry.details.nestedClasses)
        assertSame(Unavailable, entry.resolve(ClassOperation.NESTED_CLASSES))
        assertEquals(declaration, classes.reads)
        for (operation in listOf(ClassOperation.COMPANION_OBJECT, ClassOperation.COMPANION_OBJECT_INSTANCE)) {
            assertSame(Unavailable, entry.resolve(operation))
            assertEquals(declaration + "nested", classes.reads)
        }
        val members = HeaderIndex(CLASS_ANNOTATION_MASK, hidden = true)
        assertNotNull(members.entry.uniqueMember("ping", invoke = false))
        assertEquals(descriptors + listOf("nested", "other"), members.reads)
    }

    @Test fun annotationFilteringAndSubclassChecksDoNotRequireParentOrMemberTables() {
        val filter = HeaderIndex(modern)
        assertTrue(annotationMatches(filter.type, Suppress::class).isEmpty())
        assertEquals(declaration, filter.reads)
        assertEquals("subject", annotationMatches(filter.type, Deprecated::class).single().message)
        val owner = HeaderIndex(CLASS_ANNOTATION_LOOKUP)
        assertTrue(isKotlinSubclass(owner.type, Any::class))
        assertEquals(declaration, owner.reads)
    }

    @Test fun executableShortcutsReadOnlyTheRelevantTables() {
        val constructor = HeaderIndex(modern)
        assertNotNull(constructor.entry.uniqueConstructor(invoke = true))
        assertEquals(declaration, constructor.reads)
        val linked = HeaderIndex(modern)
        assertSame(linked.entry, linkedConstructorOwner(linked.type))
        assertEquals(declaration, linked.reads)
        val method = HeaderIndex(modern)
        assertNotNull(method.entry.uniqueMember("ping", invoke = true))
        assertEquals(jvm, method.reads)
    }

    @Test fun onlyBindingAPropertySwitchesJvmLookupToDescriptorOrder() {
        for (bound in listOf(false, true)) for (name in listOf("method", "property")) {
            val classes = HeaderIndex(modern)
            val ref = classes.reference(name, bound)
            val args = if (bound) emptyArray() else arrayOf(classes.type.java.getConstructor().newInstance())
            assertTrue(classes.reads.isEmpty())
            val expected = if (name == "property") "initial" else "ok"
            val order = if (bound && name == "property") descriptors else jvm
            assertEquals(expected, indexedCallable(ref).call(*args))
            assertEquals(order, classes.reads)
            assertEquals(args.size, indexedCallable(ref).parameters.size)
            assertEquals(order, classes.reads)
        }
    }

    @Test fun canonicalGettersCanPublishImmediatelyUnlessTheirDescriptorIsDeferred() {
        for (policy in listOf(0, CLASS_NESTED_ANNOTATIONS, CLASS_ANNOTATION_MASK, modern)) {
            val classes = HeaderIndex(policy)
            val target = classes.entry.details.functions.values.single { it.name == "text" }
            val ref = assertIs<CallableReference>(target.reference)
            val property = assertIs<KMutableProperty<*>>(ref)
            val calls = Registry.of(classes.type.java).lookup.calls
            indexedSetter(property)
            assertNull(calls[ref])
            val getter = indexedGetter(property)
            assertEquals("<get-text>", getter.name)
            if (policy == CLASS_ANNOTATION_MASK) {
                assertNull(calls[ref])
                assertTrue(classes.reads.isEmpty())
            } else {
                assertSame(target, calls[ref])
            }
            assertSame<KCallable<*>>(target, indexedCallable(property))
            assertSame(target, calls[ref])
            assertEquals(KVisibility.PUBLIC, getter.visibility)
        }
    }

    @Test fun accessorIdentityDoesNotForceTheDescriptor() {
        for (bound in listOf(false, true)) for (setter in listOf(false, true)) {
            for (policy in listOf(modern, CLASS_ANNOTATION_MASK)) {
                val classes = HeaderIndex(policy)
                val property = classes.property(bound)
                val accessor = if (setter) indexedSetter(property) else indexedGetter(property)
                assertEquals(if (setter) "<set-text>" else "<get-text>", accessor.name)
                assertSame(property, accessor.property)
                assertEquals(property.hashCode(), accessor.hashCode())
                val early = when {
                    bound -> declaration
                    policy == modern -> jvm
                    else -> emptyList()
                }
                assertEquals(early, classes.reads)
                assertEquals(KVisibility.PUBLIC, accessor.visibility)
                val expected = if (policy == modern && !bound) jvm else descriptors
                assertEquals(expected, classes.reads)
                val parameters = accessor.parameters
                val instance = if (bound) null else classes.type.java.getConstructor().newInstance()
                val args = parameters.associateWith { if (it.kind == KParameter.Kind.INSTANCE) instance else "new" }
                assertEquals(if (setter) Unit else "initial", accessor.callBy(args))
                if (setter) {
                    val reader = indexedGetter(property)
                    assertEquals("new", if (bound) reader.call() else reader.call(instance))
                }
                assertEquals(expected, classes.reads)
            }
        }
    }
}
