package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.BoundFunction
import io.heapy.reflekt.invocation.isOmitted
import io.heapy.reflekt.metadata.buildMetadata
import io.heapy.reflekt.model.*
import io.heapy.reflekt.model.ClassOperation.*
import io.heapy.reflekt.platform.PlatformFallback
import io.heapy.reflekt.resolution.*
import io.heapy.reflekt.selection.Unavailable
import java.lang.reflect.Proxy
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.reflect.*
import kotlin.test.*

private class Frozen(val number: Int = 17)
private class Partial
private class Unrelated
private class UnknownAnnotations
private abstract class AbstractOwner
private sealed class SealedOwner
private class Outer { inner class Inner }

/** Ordinary providers can publish a constructor table separately from expensive member metadata. */
class ConstructorBoundaryIndex : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION
    override fun register(sink: IndexSink) {
        sink.addType(Frozen::class, "", "", null, CLASS_FINAL, { table ->
            table.add(::Frozen, typeOf<(Int) -> Frozen>(), FUNCTION_CONSTRUCTOR, emptyList()) { args ->
                if (isOmitted(args[0])) Frozen() else Frozen(args[0] as Int)
            }
            table.plainParameter("number", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            table.complete(COMPLETE_CONSTRUCTORS)
        }) { error("Member table loaded by a linked constructor") }
        sink.addType(Partial::class, "", "", null, CLASS_FINAL, { it.complete(COMPLETE_PRIMARY) }) {
            error("Member table loaded by an incomplete constructor")
        }
        sink.addType(UnknownAnnotations::class, "", "", null, CLASS_FINAL, null) { }
        for ((owner, flags) in listOf(AbstractOwner::class to CLASS_ABSTRACT, SealedOwner::class to CLASS_SEALED,
                Outer.Inner::class to CLASS_INNER)) {
            sink.addType(owner, "", "", null, flags, { error("Blocked constructor table loaded") }) {
                error("Member table loaded by a blocked constructor")
            }
        }
    }
}

private annotation class MirrorOrigin(val loader: String)

class AnnotationFallback(private val original: LocalFallback = LocalFallback()) : PlatformFallback by original {
    var label = "ambient"
    var changeAccess: (KCallable<*>, Boolean) -> Unit = original::setAccessible
    override fun setAccessible(reference: KCallable<*>, value: Boolean) = changeAccess(reference, value)
    var classQuery: (KClass<*>, ClassOperation) -> Any? = original::classValue
    override fun classValue(type: KClass<*>, operation: ClassOperation) = classQuery(type, operation)
    override fun <A : Annotation> annotations(element: KAnnotatedElement, annotation: KClass<A>) =
        listOf(MirrorOrigin(label)).filterIsInstance(annotation.java)
}

private class AnnotationLoader : ClassLoader(ReflektIndex::class.java.classLoader) {
    override fun getResources(name: String) =
        if (name == "META-INF/services/io.heapy.reflekt.platform.PlatformFallback")
            parent.getResources("annotation-routing/$name")
        else super.getResources(name)
}

class ResolverBoundariesTest {
    private class Diamond : HeaderCases.Left, HeaderCases.Right, HeaderCases.Base()

    @Test fun aRepeatedInterfaceDoesNotEndAnUnsuccessfulSearchBeforeTheClassEdge() {
        val classes = HeaderClasses(Diamond::class.java.name)
        val child = classes.loadClass(Diamond::class.java.name).kotlin
        val entry = TypeEntry(child, emptyList(), emptyList(), null, CLASS_INTERFACE_ANNOTATIONS, null) {}
        entry.prepareSubclass(Unrelated::class)
        assertEquals(listOf("base", "left", "right", "root", "remote"), classes.reads)
    }

    @Test fun anUnindexedPropertyCannotAcquireADeferredAccessorFromAnIndexedOwner() {
        val index = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Frozen::class, "", "", null, CLASS_INTERFACE_ANNOTATIONS, null) { }
            }
        }))
        assertNull(index.resolveCallable(Frozen::number as CallableReference, accessor = true))
    }

    @Test fun anAbsentProviderDiffersFromIncompleteMetadataAndBlockedOwnersStayLazy() {
        assertNull(linkedConstructorOwner(Unrelated::class))
        val owner = assertNotNull(linkedConstructorOwner(Frozen::class))
        assertSame(indexedEntry(Frozen::class), owner)
        assertEquals(17, assertIs<Frozen>(owner.resolve(CREATE_INSTANCE)).number)
        assertEquals(9, assertIs<Frozen>(owner.uniqueConstructor(true)?.call(9)).number)
        val missing = assertFailsWith<LinkageError> { linkedConstructorOwner(Partial::class) }
        assertContains(missing.message.orEmpty(), "Partial")
        for (blocked in listOf(AbstractOwner::class, SealedOwner::class, Outer.Inner::class)) {
            val linked = assertNotNull(linkedConstructorOwner(blocked))
            assertEquals(blocked, linked.type)
            assertFailsWith<IllegalArgumentException> { linked.resolve(CREATE_INSTANCE) }
        }
    }

    private class Resource(private val value: Int) {
        companion object { val token = Resource::value }
    }

    @Test fun restrictedPropertySelectionAndImmediateCallHaveSeparateAccessRightsAndKinds() {
        val subject = Resource(35)
        val entry = propertyEntry()
        val property = assertIs<KProperty1<*, *>>(entry.uniqueMember("value", invoke = false))
        val direct = assertIs<KFunction<*>>(entry.uniqueMember("value", invoke = true))
        assertFailsWith<IllegalAccessException> { direct.call(subject) }
        setIndexedAccessible(property.getter, true)
        assertEquals(35, property.call(subject))
        assertFailsWith<IllegalAccessException> { direct.call(subject) }
        setIndexedAccessible(direct, true)
        setIndexedAccessible(property, false)
        assertEquals(35, direct.call(subject))
        assertFailsWith<IllegalAccessException> { property.call(subject) }
    }

    @Test fun creationRejectsTwoOptionalCandidatesAndIgnoresUnrelatedZeroArgumentMethods() {
        class Options(val code: Int = 2) {
            constructor(text: String = "") : this(text.length)
            fun size() = code
        }
        val first: KFunction1<Int, Options> = ::Options
        val second: KFunction1<String, Options> = ::Options
        fun table(two: Boolean) = TypeEntry(Options::class, emptyList(), emptyList(), null, 0, null) {
            it.complete(COMPLETE_CONSTRUCTORS)
            it.add(Options(1)::size, typeOf<() -> Int>(), 0, emptyList()) { error("Method selected") }
            it.add(first, typeOf<(Int) -> Options>(), FUNCTION_CONSTRUCTOR, emptyList()) { Options(2) }
            it.plainParameter("code", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            if (two) {
                it.add(second, typeOf<(String) -> Options>(), FUNCTION_CONSTRUCTOR, emptyList()) { Options("") }
                it.plainParameter("text", PARAMETER_VALUE or PARAMETER_OPTIONAL)
            }
        }
        assertEquals(2, assertIs<Options>(table(false).resolve(CREATE_INSTANCE)).code)
        assertFailsWith<IllegalArgumentException> { table(true).resolve(CREATE_INSTANCE) }
    }

    private inline fun withFallback(block: () -> Unit) {
        val thread = Thread.currentThread()
        val previous = thread.contextClassLoader
        try {
            thread.contextClassLoader = AnnotationLoader()
            // This loader inherits the service and defines no classes. Only the
            // scope keeps the configured provider attached across a collection.
            val scope = Registry.context()
            assertIs<AnnotationFallback>(scope.fallback)
            block()
            assertSame(scope, Registry.context())
        } finally {
            thread.contextClassLoader = previous
        }
    }

    private enum class State { ON }

    @Test fun noMemberProviderAndAnEmptyMemberTableAreDifferentResults() {
        assertNull(unindexedMembers(Unrelated::class, MEMBERS))
        withFallback {
            val provider = assertIs<AnnotationFallback>(Registry.context().fallback)
            val operations = mutableListOf<ClassOperation>()
            provider.classQuery = { type, operation ->
                assertEquals(Unrelated::class, type)
                operations.add(operation)
                if (operation == MEMBERS) listOf(Unrelated::toString) else emptyList<Any>()
            }
            assertEquals(listOf(Unrelated::toString), unindexedMembers(Unrelated::class, MEMBERS))
            assertEquals(emptyList<Any>(), unindexedMembers(Unrelated::class, DECLARED_MEMBERS))
            assertEquals(listOf(MEMBERS, DECLARED_MEMBERS), operations)
        }
        assertNull(unindexedMembers(Unrelated::class, MEMBERS))
    }

    @Test fun aRegisteredEnumBridgeSelectsItsFallbackAtCallTime() {
        val function = buildMetadata {
            registerInherited(this, "clone", typeOf<(State) -> Any>(), FUNCTION_PROTECTED)
            plainParameter(null, PARAMETER_INSTANCE)
        }.functions.values.single()
        fun failure() = assertFailsWith<java.lang.reflect.InvocationTargetException> { function.call(State.ON) }.cause
        assertIs<UnsupportedOperationException>(failure())
        withFallback {
            val denied = IllegalAccessException("clone is inaccessible")
            val provider = assertIs<AnnotationFallback>(Registry.context().fallback)
            var attempts = 0
            provider.changeAccess = { handle, grant ->
                attempts++
                assertTrue(grant)
                assertEquals(State::class, assertIs<FunctionReferenceImpl>(handle).owner)
                assertEquals("clone()Ljava/lang/Object;", handle.signature)
                throw denied
            }
            assertSame(denied, failure())
            assertEquals(1, attempts)
        }
        assertIs<UnsupportedOperationException>(failure())
    }

    @Test fun enumBridgesPreferTheDeclaringLoadersProviderEvenWhenAnotherIsAvailable() {
        val loader = ScopeClasses(AnnotationLoader(), State::class.java.name)
        val owner = loader.loadClass(State::class.java.name)
        val receiver = owner.enumConstants.single()
        val provider = assertIs<AnnotationFallback>(Registry.of(owner).fallback)
        val denied = IllegalAccessException("owner")
        val calls = mutableListOf<String>()
        provider.changeAccess = { handle, grant ->
            assertTrue(grant)
            assertEquals(owner.kotlin, assertIs<FunctionReferenceImpl>(handle).owner)
            calls.add(handle.name)
            throw denied
        }
        for (name in listOf("clone", "finalize")) {
            val bridge = buildMetadata {
                val signature = classType(Function1::class, false, false,
                    KTypeProjection.invariant(classType(owner.kotlin, false, false)),
                    KTypeProjection.invariant(if (name == "clone") typeOf<Any>() else typeOf<Unit>()))
                registerInherited(this, name, signature, FUNCTION_PROTECTED)
                plainParameter(null, PARAMETER_INSTANCE)
            }.functions.values.single()
            fun checkOwner() {
                val failure = assertFailsWith<java.lang.reflect.InvocationTargetException> { bridge.call(receiver) }
                assertSame(denied, failure.cause)
            }
            checkOwner()
            withFallback {
                assertNotSame(provider, Registry.context().fallback)
                checkOwner()
            }
        }
        assertEquals(listOf("clone", "clone", "finalize", "finalize"), calls)
    }

    @Test fun enumBridgesRequestAccessForTheSpecificJvmSignatureBeforeCallingIt() {
        val denied = IllegalAccessException("rejected by fallback")
        val requests = mutableListOf<String>()
        val provider = object : PlatformFallback by LocalFallback() {
            override fun setAccessible(reference: KCallable<*>, value: Boolean) {
                assertTrue(value)
                val token = assertIs<FunctionReferenceImpl>(reference)
                assertEquals(State::class, token.owner)
                assertSame(CallableReference.NO_RECEIVER, token.boundReceiver)
                requests.add(token.signature)
                throw denied
            }
        }
        for (name in listOf("clone", "finalize")) {
            val method = io.heapy.reflekt.invocation.ProtectedEnumMethod(State::class.java, name)
            assertSame(denied, assertFailsWith<IllegalAccessException> { method.invokeOpened(State.ON, provider) })
        }
        assertEquals(listOf("clone()Ljava/lang/Object;", "finalize()V"), requests)
    }

    @Test fun inheritedSelectionRechecksTheContextWithoutInvalidatingDeclaredOrStaticRows() {
        fun entry(extra: Int) = TypeEntry(State::class, emptyList(), emptyList(), null, CLASS_ENUM, null) {
            it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES or COMPLETE_STATICS or extra)
            it.add(State::ordinal, typeOf<(State) -> Int>(), FUNCTION_PUBLIC, emptyList()) { State.ON.ordinal }
            it.plainParameter(null, PARAMETER_INSTANCE)
        }
        val replaceable = entry(UNINDEXED_PARENT)
        val fixed = entry(0)
        val rows = listOf(State::ordinal)
        assertEquals(rows, replaceable.resolve(MEMBERS))
        assertEquals(rows, fixed.resolve(MEMBERS))
        withFallback {
            assertSame(Unavailable, replaceable.resolve(MEMBERS))
            assertEquals(rows, fixed.resolve(MEMBERS))
            assertEquals(emptyList<Any>(), replaceable.resolve(DECLARED_MEMBERS))
            assertEquals(emptyList<Any>(), replaceable.resolve(STATIC_FUNCTIONS))
        }
        assertEquals(rows, replaceable.resolve(MEMBERS))
    }

    @Test fun annotationsChooseTheirDeclarationLoaderAndRespectAnExplicitEmptyTable() {
        val owner = Proxy.newProxyInstance(AnnotationLoader(), arrayOf(Runnable::class.java)) { _, _, _ -> null }
        val provider = assertIs<AnnotationFallback>(Registry.of(owner.javaClass).fallback)
        provider.label = "declaration"
        val token = FunctionReferenceImpl(1, owner.javaClass, "run", "run()V", 0)
        val local = buildMetadata {
            add(Resource.token, typeOf<(Resource) -> Int>(), FUNCTION_PUBLIC, emptyList()) { 1 }
            plainParameter(null, PARAMETER_INSTANCE)
        }.functions.getValue(Resource.token)
        val independent = object : KAnnotatedElement { override val annotations = listOf(MirrorOrigin("own")) }
        val bound = BoundFunction(local, Resource(2))
        val property = assertIs<KProperty1<*, *>>(propertyEntry().uniqueMember("value", invoke = false))
        val getterParameter = indexedGetter1(property).parameters.single()
        withFallback {
            assertEquals(listOf(MirrorOrigin("ambient")), annotationMatches(Unrelated::class, MirrorOrigin::class))
            assertEquals(listOf(MirrorOrigin("declaration")), annotationMatches(owner.javaClass.kotlin, MirrorOrigin::class))
            assertEquals(listOf(MirrorOrigin("declaration")), annotationMatches(token, MirrorOrigin::class))
            assertEquals(listOf(MirrorOrigin("ambient")), annotationMatches(independent, MirrorOrigin::class))
            assertEquals(listOf(MirrorOrigin("ambient")), annotationMatches(UnknownAnnotations::class, MirrorOrigin::class))
            assertEquals(listOf(MirrorOrigin("ambient")), annotationMatches(Unrelated::toString, MirrorOrigin::class))
            assertEquals(emptyList(), annotationMatches(bound, MirrorOrigin::class))
            assertEquals(emptyList(), annotationMatches(getterParameter, MirrorOrigin::class))
            assertEquals(emptyList(), annotationMatches(local, MirrorOrigin::class))
            assertEquals(emptyList(), annotationMatches(local.parameters.single(), MirrorOrigin::class))
        }
        assertEquals(listOf(MirrorOrigin("own")), annotationMatches(independent, MirrorOrigin::class))
    }

    private fun propertyEntry() = TypeEntry(Resource::class, emptyList(), emptyList(), null, 0, null) {
        it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
        it.add(Resource.token, typeOf<(Resource) -> Int>(), FUNCTION_PRIVATE, emptyList()) { args ->
            Resource.token.get(args[0] as Resource)
        }
        it.plainParameter(null, PARAMETER_INSTANCE)
    }

    private class Offset(val amount: Int) { fun add(delta: Int) = amount + delta }

    private class Token(receiver: Any = CallableReference.NO_RECEIVER) : FunctionReferenceImpl(
        if (receiver === CallableReference.NO_RECEIVER) 2 else 1, receiver, Offset::class.java, "add", "add(I)I", 0,
    ) {
        override fun equals(other: Any?) = this === other
        override fun hashCode() = System.identityHashCode(this)
    }

    @Test fun onlyABoundTokenMayMatchBySignatureAndItsKeysFollowTheReceiver() {
        val declaration = Token()
        val table = Lookup(listOf(object : ReflektIndex {
            override fun formatVersion() = IndexFormat.VERSION
            override fun register(sink: IndexSink) {
                sink.addType(Offset::class, "", "", null, CLASS_FINAL, null) {
                    it.add(declaration, typeOf<(Offset, Int) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args ->
                        (args[0] as Offset).add(args[1] as Int)
                    }
                    it.plainParameter(null, PARAMETER_INSTANCE)
                    it.plainParameter("delta", PARAMETER_VALUE)
                }
            }
        }))
        val row = Offset(40)
        assertEquals(42, table.resolveCallable(declaration)?.call(row, 2))
        assertNull(table.resolveCallable(Token()))
        val first = assertNotNull(table.resolveCallable(Token(row)))
        val alias = assertNotNull(table.resolveCallable(Token(row)))
        val foreign = assertNotNull(table.resolveCallable(Token(Offset(40))))
        assertEquals(42, first.callBy(mapOf(alias.parameters.single() to 2)))
        assertFailsWith<IllegalArgumentException> { first.callBy(mapOf(foreign.parameters.single() to 2)) }
    }
}
