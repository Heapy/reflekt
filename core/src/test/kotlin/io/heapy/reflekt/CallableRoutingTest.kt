package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.platform.PlatformFallback
import io.heapy.reflekt.resolution.*
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.*
import kotlin.test.*

class LocalOwner(val value: Int) {
    fun read() = value
    fun extra(delta: Int) = value + delta
    fun format(prefix: String, delta: Int) = prefix + (value + delta)
}

class LocalReference(owner: Class<*>) : FunctionReferenceImpl(1, owner, "read", "read()I", 0)

class LocalIndex : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION

    override fun register(sink: IndexSink) {
        sink.addType(LocalOwner::class, "", "", null, CLASS_FINAL, { constructors ->
            constructors.add(::LocalOwner, typeOf<(Int) -> LocalOwner>(), FUNCTION_CONSTRUCTOR, emptyList()) {
                LocalOwner(it[0] as Int)
            }
            constructors.plainParameter("value", PARAMETER_VALUE)
            constructors.complete(COMPLETE_CONSTRUCTORS)
        }) { members ->
            val read = sharedFunction(LocalOwner::class, "read", "read()I", LocalOwner::read)
            members.addShared(read, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<LocalOwner>(), null)
            members.plainParameter(null, PARAMETER_INSTANCE)
            members.add(LocalOwner::value, typeOf<(LocalOwner) -> Int>(), FUNCTION_PUBLIC, emptyList()) {
                (it[0] as LocalOwner).value
            }
            members.plainParameter(null, PARAMETER_INSTANCE)
            members.add(LocalOwner::format, typeOf<(LocalOwner, String, Int) -> String>(), FUNCTION_PUBLIC, emptyList()) {
                (it[0] as LocalOwner).format(it[1] as String, it[2] as Int)
            }
            members.plainParameter(null, PARAMETER_INSTANCE)
            members.plainParameter("prefix", PARAMETER_CONTEXT)
            members.plainParameter("delta", PARAMETER_VALUE)
        }
    }
}

/** Loaded through a sibling's services. No fallback is installed in the primary registry. */
class LocalFallback : PlatformFallback {
    private val grants = java.util.IdentityHashMap<KCallable<*>, Boolean>()
    override fun accessible(reference: KCallable<*>) = grants[reference] == true
    override fun setAccessible(reference: KCallable<*>, value: Boolean) { grants[reference] = value }

    override fun invokeInherited(reference: KFunction<*>, args: Arguments, completion: Continuation<Any?>?): Any? {
        check(completion == null)
        val owner = checkNotNull(args[0])
        return owner.javaClass.getMethod(reference.name, Int::class.javaPrimitiveType).invoke(owner, args[1])
    }

    override fun classValue(type: KClass<*>, operation: ClassOperation) = error("Unexpected $operation")
    override fun isSubtype(type: KType, other: KType) = error("Unexpected subtype lookup")
    override fun createType(
        classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean, annotations: List<Annotation>,
    ) = error("Unexpected type construction")
    override fun <A : Annotation> annotations(element: KAnnotatedElement, annotation: KClass<A>) = error("Unexpected annotations")
    override suspend fun <R> callSuspend(reference: KCallable<R>, args: Arguments) = error("Unexpected callSuspend")
    override suspend fun <R> callSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>) = error("Unexpected callSuspendBy")
}

private class Isolated : ClassLoader(ReflektIndex::class.java.classLoader) {
    private val local = listOf(LocalOwner::class.java.name, LocalIndex::class.java.name, LocalReference::class.java.name)
    val owner: Class<*> = loadClass(LocalOwner::class.java.name)

    override fun getResources(name: String) = if (name.startsWith("META-INF/services/io.heapy.reflekt.")) {
        parent.getResources("isolated/$name")
    } else super.getResources(name)

    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (local.none { name == it || name.startsWith("$it$") }) return super.loadClass(name, resolve)
        return synchronized(getClassLoadingLock(name)) {
            findLoadedClass(name) ?: run {
                val path = name.replace('.', '/') + ".class"
                val bytes = checkNotNull(parent.getResourceAsStream(path)).use { it.readBytes() }
                defineClass(name, bytes, 0, bytes.size).also { if (resolve) resolveClass(it) }
            }
        }
    }

    fun instance(value: Int): Any {
        val constructor = FunctionReferenceImpl(1, owner, "<init>", "<init>(I)V", 0)
        return checkNotNull(indexedFunction(constructor).call(value)).also { check(it.javaClass === owner) }
    }
}

class CallableRoutingTest {
    @Test fun equivalentJvmSignaturesStayInsideTheirDeclaringLoader() {
        val left = Isolated()
        val right = Isolated()
        val first = left.instance(17)
        val second = right.instance(23)
        val fromSibling = right.loadClass(LocalReference::class.java.name).getConstructor(Class::class.java)
            .newInstance(left.owner) as KFunction<*>
        val declared = object : FunctionReferenceImpl(1, left.owner, "read", "read()I", 0), DeclaredReference {
            override val declaringClass = left.owner
        }
        val shared = sharedFunction(left.owner.kotlin, "read", "read()I") { _: Any -> error("Unlinked call") }
        val lookup = assertNotNull(indexedEntry(left.owner.kotlin)).details
        val method = lookup.functions.values.single { it.name == "read" }
        val canonical = assertIs<SharedFunction>(method.reference)
        assertNull(canonical.canonical)
        for (reference in listOf(fromSibling, declared, shared, canonical)) {
            assertSame<KFunction<*>>(method, indexedFunction(reference))
            assertEquals(17, indexedCallable(reference).call(first))
            assertFailsWith<IllegalArgumentException> { indexedCallable(reference).call(second) }
        }
        assertSame(method, canonical.canonical)
        assertNull((shared as SharedFunction).canonical)
        val property = object : PropertyReference1Impl(left.owner, "value", "getValue()I", 0) {}
        assertEquals(17, indexedGetter1(property).call(first))
        val original = LocalOwner::extra
        assertSame(original, indexedFunction(original))
    }

    @Test fun unindexedCallsUseTheOwnersFallbackBeforeConsultingTheThreadContext() {
        val left = Isolated()
        val right = Isolated()
        val owner = left.instance(17)
        val read = FunctionReferenceImpl(1, left.owner, "read", "read()I", 0)
        val extra = FunctionReferenceImpl(2, left.owner, "extra", "extra(I)I", 0)
        val getter = indexedGetter1(PropertyReference1Impl(left.owner, "value", "getValue()I", 0))
        val direct = indexedFunction(read)
        val provider = assertIs<LocalFallback>(Registry.of(left.owner).fallback)
        val thread = Thread.currentThread()
        val old = thread.contextClassLoader
        try {
            thread.contextClassLoader = right
            val ambient = assertIs<LocalFallback>(fallback)
            assertNotSame(provider, ambient)
            assertSame(provider, callableFallback(extra))
            assertSame(provider, callableFallback(getter))
            assertSame(ambient, callableFallback(LocalOwner::read))
            assertSame(ambient, callableFallback(object : KFunction<Int> by LocalOwner::read {}))
            setIndexedAccessible(extra, true)
            assertTrue(indexedAccessible(extra))
            assertTrue(provider.accessible(extra))
            assertFalse(ambient.accessible(extra))
            setIndexedAccessible(direct, true)
            assertTrue(indexedAccessible(direct))
            assertFalse(ambient.accessible(direct))
            assertEquals(17, callInherited(read, arrayOf(owner), null))
            assertEquals(42, callInherited(extra, arrayOf(owner, 25), null))
        } finally {
            thread.contextClassLoader = old
        }
    }

    @OptIn(ExperimentalContextParameters::class)
    @Test fun boundContextsAffectBothDispatchAndNamedArgumentIdentity() {
        val scope = Isolated()
        val owner = scope.instance(40)
        val signature = "format(Ljava/lang/String;I)Ljava/lang/String;"
        fun bound(prefix: String) = indexedFunction(FunctionReferenceImpl(
            1, arrayOf<Any?>(prefix), owner, scope.owner, "format", signature, 0,
        ))
        val first = bound("a")
        val second = bound("b")
        val key = first.parameters.single()
        assertEquals("a42", first.callBy(mapOf(key to 2)))
        assertNotEquals(key, second.parameters.single())
        assertFailsWith<IllegalArgumentException> { second.callBy(mapOf(key to 2)) }
        val contextOnly = FunctionReferenceImpl(2, arrayOf<Any?>("c"), scope.owner, "format", signature, 0)
        assertEquals("c43", indexedFunction(contextOnly).call(owner, 3))
        val ordinary = FunctionReferenceImpl(2, owner, scope.owner, "format", signature, 0)
        assertEquals("ordinary44", indexedFunction(ordinary).call("ordinary", 4))
        val miss = FunctionReferenceImpl(1, owner, scope.owner, "format", "format(I)V", 0)
        assertSame(miss, indexedFunction(miss))
    }
}
