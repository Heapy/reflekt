package io.heapy.reflekt

import io.heapy.reflekt.index.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.resolution.readClassFlag
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.types.isKotlinSubclass
import kotlin.reflect.KClass
import kotlin.reflect.KVisibility
import kotlin.test.*

// Give every observation its own uninitialized enums and JVM annotation cache.
internal open class HeaderClasses(vararg local: String) :
    ScopeClasses(HeaderClasses::class.java.classLoader, HeaderCases::class.java.name, *local) {
    val reads = mutableListOf<String>()
    val child = loadClass(HeaderCases.Child::class.java.name).kotlin
}

internal class HeaderCases {
    enum class ChildValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "child" } }
    enum class BaseValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "base" } }
    enum class RootValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "root" } }
    enum class LeftValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "left" } }
    enum class RightValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "right" } }
    enum class NestedValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "nested" } }
    enum class RemoteValue { YES; init { (javaClass.classLoader as HeaderClasses).reads += "remote" } }

    annotation class Local(val value: ChildValue = ChildValue.YES)
    annotation class Parent(val value: BaseValue = BaseValue.YES)
    annotation class Ancestor(val value: RootValue = RootValue.YES)
    annotation class First(val value: LeftValue = LeftValue.YES)
    annotation class Second(val value: RightValue = RightValue.YES)
    annotation class Member(val value: NestedValue = NestedValue.YES)
    annotation class FromBase(val value: RemoteValue = RemoteValue.YES)

    @Ancestor interface Root
    @First interface Left : Root
    @Second interface Right : Root
    @FromBase interface Remote
    @Member @JvmInline value class Code(val value: Int)
    @Parent open class Base : Remote
    @Local class Implementor : Left, Right
    @Local class Mixed : Left, Base(), Right
    @Local class Child : Base(), Left, Right {
        @Member class Nested
    }

    @First interface Input<T, U>
    open class Pairing<T>
    class MixedEdges<T> :
        Input<Array<List<Remote>>, MutableList<in Code>>,
        Pairing<Array<Root>>(), Right, Comparable<T> {
        override fun compareTo(other: T) = 0
    }
}

class ClassAnnotationLookupTest {
    private val declaration = listOf("child", "base")
    private val descriptors = declaration + listOf("left", "right", "remote", "root")
    private val jvm = declaration + listOf("remote", "left", "root", "right")

    @Test fun anExcludedDescriptorResolvesArgumentsOnEachEdgeInKotlinOrder() {
        fun verify(operation: ClassOperation, dispatch: Int, vararg expected: String) {
            val classes = HeaderClasses()
            val owner = classes.loadClass(HeaderCases.MixedEdges::class.java.name).kotlin
            prepareClassQuery(owner, operation, CLASS_INTERFACE_ANNOTATIONS or dispatch)
            assertEquals(expected.toList(), classes.reads)
        }
        verify(ClassOperation.DECLARED_MEMBERS, 0, "left", "remote", "nested", "root", "right")
        verify(ClassOperation.MEMBERS, 0, "left", "remote", "nested", "root", "right")
        verify(ClassOperation.SUPERTYPES, 0, "left")
        verify(ClassOperation.DECLARED_MEMBERS, CLASS_JVM_MEMBER_DISPATCH)
        verify(ClassOperation.MEMBERS, CLASS_JVM_MEMBER_DISPATCH, "left", "right", "root")
    }

    private fun HeaderClasses.entry(bits: Int) = TypeEntry(
        child, emptyList(), emptyList(), { reads += "instance"; this }, bits or CLASS_FINAL,
        { reads += "constructors" }, { reads += "members" },
    )

    @Test fun queriesReadTheJvmHeaderBeforeReturningAnIndexedFact() {
        for (operation in listOf(ClassOperation.IS_FINAL, ClassOperation.VISIBILITY, ClassOperation.OBJECT_INSTANCE)) {
            val classes = HeaderClasses()
            val entry = classes.entry(CLASS_ANNOTATION_LOOKUP)
            assertTrue(entry.has(CLASS_FINAL))
            assertTrue(entry.has(ClassOperation.IS_FINAL))
            assertTrue(classes.reads.isEmpty())
            val value = entry.resolve(operation)
            when (operation) {
                ClassOperation.IS_FINAL -> assertEquals(true, value)
                ClassOperation.VISIBILITY -> assertEquals(KVisibility.PUBLIC, value)
                else -> assertSame(classes, value)
            }
            val instance = if (operation == ClassOperation.OBJECT_INSTANCE) listOf("instance") else emptyList()
            assertEquals(declaration + instance, classes.reads)
        }
        val classes = HeaderClasses()
        assertFalse(classes.entry(CLASS_ANNOTATION_LOOKUP).readClassFlag(CLASS_DATA))
        assertEquals(declaration, classes.reads)
    }

    @Test fun aConstructorOnlyLookupPreservesTheSeparateTable() {
        val classes = HeaderClasses()
        classes.entry(CLASS_ANNOTATION_MASK).resolve(ClassOperation.CONSTRUCTORS)
        assertEquals(declaration + "constructors", classes.reads)
    }

    @Test fun literalAndDynamicReadsFollowTheSameDispatchPolicy() {
        fun verify(bits: Int, expected: List<String>, operation: ClassOperation) {
            val policy = bits or CLASS_ANNOTATION_LOOKUP or CLASS_INTERFACE_ANNOTATIONS or CLASS_NESTED_ANNOTATIONS
            val literal = HeaderClasses()
            prepareClassQuery(literal.child, operation, policy)
            assertEquals(expected, literal.reads)
            val dynamic = HeaderClasses()
            dynamic.entry(policy).resolve(operation)
            assertEquals(expected + "members", dynamic.reads)
        }
        for (operation in listOf(ClassOperation.MEMBERS, ClassOperation.DECLARED_MEMBERS,
            ClassOperation.MEMBER_PROPERTIES, ClassOperation.DECLARED_FUNCTIONS)) {
            verify(0, descriptors + "nested", operation)
        }
        verify(CLASS_JVM_MEMBER_DISPATCH, jvm, ClassOperation.MEMBERS)
        verify(CLASS_JVM_MEMBER_DISPATCH, declaration, ClassOperation.DECLARED_MEMBERS)
        verify(0, declaration, ClassOperation.NESTED_CLASSES)
        verify(0, declaration + "nested", ClassOperation.COMPANION_OBJECT)
        verify(0, declaration, ClassOperation.SUPERTYPES)
        verify(0, jvm, ClassOperation.ALL_SUPERCLASSES)
    }

    @Test fun descriptorsDoNotInspectNestedClassesForCallableReferences() {
        for (bound in listOf(false, true)) {
            val classes = HeaderClasses()
            val policy = CLASS_ANNOTATION_LOOKUP or CLASS_INTERFACE_ANNOTATIONS or CLASS_NESTED_ANNOTATIONS
            val entry = classes.entry(policy or CLASS_JVM_MEMBER_DISPATCH)
            entry.prepareCallable(::Any, boundProperty = false)
            assertEquals(declaration, classes.reads)
            entry.prepareCallable(String::length, boundProperty = bound)
            assertEquals(if (bound) descriptors else jvm, classes.reads)
        }
    }

    private fun HeaderClasses.signatures(extra: Int = 0): TypeEntry {
        fun local(type: KClass<*>) = loadClass(type.java.name).kotlin
        return TypeEntry(child, emptyList(), emptyList(), null, CLASS_SIGNATURE_ANNOTATIONS or extra, null) { table ->
            val types = mutableListOf(local(HeaderCases.Left::class), local(HeaderCases.Right::class))
            table.signatureHeaders("length", true, types)
            types.clear()
            table.signatureHeaders("length", false, listOf(local(HeaderCases.Root::class)))
            table.signatureHeaders("isEmpty", false, listOf(local(HeaderCases.Remote::class)))
        }
    }

    @Test fun onlyDescriptorsResolveAllSignaturesBeforeNestedTypes() {
        for (operation in listOf(ClassOperation.MEMBERS, ClassOperation.DECLARED_FUNCTIONS,
            ClassOperation.MEMBER_PROPERTIES, ClassOperation.STATIC_FUNCTIONS, ClassOperation.DECLARED_MEMBER_PROPERTIES)) {
            val classes = HeaderClasses()
            val entry = classes.signatures(CLASS_NESTED_ANNOTATIONS)
            entry.prepareQuery(ClassOperation.CONSTRUCTORS)
            entry.prepareQuery(ClassOperation.TYPE_PARAMETERS)
            assertTrue(classes.reads.isEmpty())
            entry.prepareQuery(operation)
            assertEquals(listOf("left", "right", "root", "remote", "nested"), classes.reads)
            val jvm = HeaderClasses()
            jvm.signatures(CLASS_JVM_MEMBER_DISPATCH).prepareQuery(operation)
            val declared = operation == ClassOperation.DECLARED_FUNCTIONS || operation == ClassOperation.DECLARED_MEMBER_PROPERTIES
            assertEquals(if (declared) emptyList() else listOf("root", "remote"), jvm.reads)
        }
    }

    @Test fun unboundJvmReferencesCombineOverloadsByNameWhileDescriptorsSeparateProperties() {
        for (policy in listOf(0, CLASS_JVM_MEMBER_DISPATCH)) {
            val properties = HeaderClasses()
            val entry = properties.signatures(policy)
            entry.prepareCallable(::Any, boundProperty = false)
            assertTrue(properties.reads.isEmpty())
            entry.prepareCallable(String::length, boundProperty = false)
            val property = listOf("left", "right")
            val unbound = if (policy == 0) property else listOf("root")
            assertEquals(unbound, properties.reads)
            entry.prepareCallable(String::length, boundProperty = true)
            assertEquals((unbound + property).distinct(), properties.reads)
            val functions = HeaderClasses()
            functions.signatures(policy).prepareCallable(String::isEmpty, boundProperty = false)
            assertEquals(listOf("remote"), functions.reads)
        }
    }

    @Test fun aSuccessfulSubclassSearchSkipsTheRemainingBranches() {
        fun verify(target: KClass<*>, expected: List<String>) {
            val classes = HeaderClasses()
            val entry = classes.entry(CLASS_ANNOTATION_MASK)
            entry.prepareSubclass(classes.loadClass(target.java.name).kotlin)
            assertEquals(expected, classes.reads)
        }
        verify(HeaderCases.Base::class, declaration)
        verify(HeaderCases.Left::class, declaration + "remote")
        verify(HeaderCases.Right::class, declaration + listOf("remote", "left", "root"))
        verify(String::class, jvm)
    }

    @Test fun unindexedSubclassSearchReadsOnlyTheVisitedHeaders() {
        val classes = HeaderClasses()
        val child = classes.child
        val target = classes.loadClass(HeaderCases.Left::class.java.name).kotlin
        assertNull(indexedEntry(child))
        assertTrue(isKotlinSubclass(child, child))
        assertTrue(classes.reads.isEmpty())
        assertTrue(isKotlinSubclass(child, target))
        assertEquals(declaration + "remote", classes.reads)
        assertFalse(isKotlinSubclass(child, String::class))
        assertEquals(jvm, classes.reads)
    }

    @Test fun aForeignTargetStillRequiresAnExhaustiveParentLookup() {
        val classes = HeaderClasses()
        val target = object : KClass<String> by String::class {
            override val supertypes get() = error("The target has no role in traversal")
        }
        assertFalse(isKotlinSubclass(classes.child, target))
        assertEquals(jvm, classes.reads)
    }

    @Test fun unindexedLeadingInterfacesAreReadBeforeTheImplicitAny() {
        val classes = HeaderClasses()
        val owner = classes.loadClass(HeaderCases.Implementor::class.java.name).kotlin
        val target = classes.loadClass(HeaderCases.Left::class.java.name).kotlin
        assertTrue(isKotlinSubclass(owner, target))
        assertEquals(listOf("child", "left", "right"), classes.reads)
        assertTrue(isKotlinSubclass(owner, Any::class))
        assertEquals(listOf("child", "left", "right", "root"), classes.reads)
    }

    @Test fun anUnindexedSuperclassKeepsItsPositionBetweenInterfaceBranches() {
        val classes = HeaderClasses()
        val owner = classes.loadClass(HeaderCases.Mixed::class.java.name).kotlin
        val target = classes.loadClass(HeaderCases.Base::class.java.name).kotlin
        prepareClassQuery(owner, ClassOperation.SUPERTYPES, CLASS_ANNOTATION_MASK)
        assertEquals(declaration + "left", classes.reads)
        assertTrue(isKotlinSubclass(owner, target))
        assertEquals(declaration + listOf("left", "root"), classes.reads)
        prepareClassQuery(owner, ClassOperation.ALL_SUPERCLASSES, CLASS_ANNOTATION_MASK)
        assertEquals(declaration + listOf("left", "root", "remote", "right"), classes.reads)
    }

    @Test fun unrelatedClassesStayColdEvenWhenTheirQueriesAreIdentical() {
        val classes = HeaderClasses()
        val entry = classes.entry(0)
        assertTrue(entry.readClassFlag(CLASS_FINAL))
        entry.prepareSubclass(Any::class)
        entry.prepareCallable(String::length, boundProperty = true)
        prepareClassQuery(classes.child, ClassOperation.MEMBERS, 0)
        assertTrue(classes.reads.isEmpty())
    }
}
