package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.*
import io.heapy.reflekt.model.*
import io.heapy.reflekt.platform.PlatformFallback
import io.heapy.reflekt.resolution.*
import java.io.ByteArrayOutputStream
import java.io.NotSerializableException
import java.io.ObjectOutputStream
import java.net.URL
import java.net.URLClassLoader
import java.util.Collections
import java.util.Enumeration
import kotlin.coroutines.Continuation
import kotlin.jvm.internal.FunctionReferenceImpl
import kotlin.jvm.internal.PropertyReference0Impl
import kotlin.jvm.internal.PropertyReference1Impl
import kotlin.reflect.*
import kotlin.test.*

class LocalOwner(val value: Int) {
    val alias get() = value
    fun read() = value
    fun extra(delta: Int) = value + delta
    fun plus(delta: Int) = value + delta
    fun format(prefix: String, delta: Int) = prefix + (value + delta)
}

class LocalReference(owner: Class<*>) : FunctionReferenceImpl(1, owner, "read", "read()I", 0)

class HostReferenceIndex : ReflektIndex {
    class Row(val value: Int) { fun read() = value }

    class Retained(private val seed: Int) {
        private fun plus(delta: Int) = seed + delta

        companion object {
            val handle = sharedFunctionReference(Retained::class, "plus", "plus(I)I", 2)
            fun register(table: io.heapy.reflekt.metadata.MetadataBuilder) {
                table.addPlain(handle, FUNCTION_PRIVATE, typeOf<Int>(), typeOf<Retained>(), typeOf<Int>()) { args ->
                    (args[0] as Retained).plus(args[1] as Int)
                }
                table.plainParameter(null, PARAMETER_INSTANCE)
                table.plainParameter("delta", PARAMETER_VALUE)
            }
        }
    }

    class PluginGetter(owner: Class<*>) : PropertyReference1Impl(owner, "alias", "getAlias()I", 0) {
        var hashes = 0
        override fun hashCode() = super.hashCode().also { hashes++ }
    }

    companion object {
        var reads = 0
        val token: KFunction<*> = object : FunctionReferenceImpl(1, Row::class.java, "read", "read()I", 0) {
            override fun getOwner() = super.getOwner().also { reads++ }
            override fun equals(other: Any?) = this === other
            override fun hashCode() = System.identityHashCode(this)
        }
    }

    override fun formatVersion() = IndexFormat.VERSION

    override fun register(sink: IndexSink) {
        sink.addType(Retained::class, "", "", null, CLASS_FINAL, null) { Retained.register(it) }
        sink.addType(Row::class, "", "", null, CLASS_FINAL, null) { table ->
            table.add(token, typeOf<(Row) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args -> (args[0] as Row).read() }
            table.plainParameter(null, PARAMETER_INSTANCE)
        }
    }
}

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
            val read = sharedFunctionReference(LocalOwner::class, "read", "read()I", 1)
            members.add(read, typeOf<(LocalOwner) -> Int>(), FUNCTION_PUBLIC, emptyList()) { args ->
                (args[0] as LocalOwner).read()
            }
            members.plainParameter(null, PARAMETER_INSTANCE)
            val plus = sharedFunctionReference(LocalOwner::class, "plus", "plus(I)I", 2)
            members.addPlain(plus, FUNCTION_PUBLIC, typeOf<Int>(), typeOf<LocalOwner>(), typeOf<Int>(),
                PairInvoker { owner, delta -> (owner as LocalOwner).plus(delta as Int) })
            members.plainParameter(null, PARAMETER_INSTANCE)
            members.plainParameter("delta", PARAMETER_VALUE)
            members.add(LocalOwner::value, typeOf<(LocalOwner) -> Int>(), FUNCTION_PUBLIC, emptyList()) {
                (it[0] as LocalOwner).value
            }
            members.plainParameter(null, PARAMETER_INSTANCE)
            members.add(HostReferenceIndex.PluginGetter(LocalOwner::class.java), typeOf<(LocalOwner) -> Int>(),
                FUNCTION_PUBLIC, emptyList()) { (it[0] as LocalOwner).alias }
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
    override fun annotationDefault(type: KClass<*>, name: String) = error("Unexpected default")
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
    class ReadPlugin : Runnable {
        override fun run() {
            val scope = Isolated()
            val owner = scope.owner.getConstructor(Int::class.javaPrimitiveType).newInstance(17)
            check(indexedFunction(LocalReference(scope.owner)).call(owner) == 17)
        }
    }

    class LoadHost : Runnable {
        override fun run() { Registry.of(ReflektIndex::class.java).lookup }
    }

    @Test fun pluginLookupNeitherStartsNorReentersHostDiscovery() {
        val roots = listOf(javaClass, ReflektIndex::class.java, Unit::class.java,
            Class.forName("io.heapy.reflekt.access.FunctionHandle"))
        val urls = roots.map { it.protectionDomain.codeSource.location }.toTypedArray()
        val fixtures = javaClass.classLoader
        var visits = 0
        lateinit var read: Runnable
        val host = object : URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
            override fun getResources(name: String): Enumeration<URL> {
                if (name.startsWith("isolated/")) return fixtures.getResources(name)
                if (name != "META-INF/services/io.heapy.reflekt.index.ReflektIndex") return super.getResources(name)
                visits++
                read.run()
                return Collections.emptyEnumeration()
            }
        }
        host.use { loader ->
            fun probe(type: Class<*>) = loader.loadClass(type.name).getDeclaredConstructor().newInstance() as Runnable
            read = probe(ReadPlugin::class.java)
            read.run()
            assertEquals(0, visits)
            probe(LoadHost::class.java).run()
            assertEquals(1, visits)
        }
    }

    @Test fun aRetainedPrivateHandleUsesTheGrantFromItsFirstLazyLookup() {
        // A provider retains its handle after first resolution. Repeated runs in one JVM need a fresh provider.
        val probe = FirstLookup::class.java
        repeat(2) {
            val loader = ScopeClasses(javaClass.classLoader, HostReferenceIndex::class.java.name, probe.name)
            val check = loader.loadClass(probe.name).getDeclaredConstructor().newInstance() as Runnable
            check.run()
        }
    }

    class FirstLookup : Runnable {
        override fun run() {
            val handle = HostReferenceIndex.Retained.handle
            val owner = HostReferenceIndex.Retained(17)
            val typed = assertIs<SharedFunction>(handle)
            assertNull(typed.canonical)
            val resolved = indexedCallable(handle)
            val alias = assertIs<SharedFunction>(sharedFunctionReference(owner::class, "plus", "plus(I)I", 2))
            assertEquals(typed, alias)
            val other = indexedCallable(alias)
            assertNull(alias.canonical)
            assertFailsWith<IllegalAccessException> { resolved.call(owner, 25) }
            setIndexedAccessible(resolved, true)
            try {
                assertEquals(42, resolved.call(owner, 25))
                assertEquals(42, typed.invoke(owner, 25))
                assertSame(resolved, indexedCallable(handle))
                assertFalse(indexedAccessible(alias))
                assertFailsWith<IllegalAccessException> { other.call(owner, 25) }
            } finally {
                setIndexedAccessible(resolved, false)
            }
            setIndexedAccessible(alias, true)
            try {
                assertEquals(42, other.call(owner, 25))
                assertEquals(42, indexedCallable(alias).call(owner, 25))
                assertNull(alias.canonical)
                assertFalse(indexedAccessible(handle))
                assertFailsWith<IllegalAccessException> { resolved.call(owner, 25) }
                assertFailsWith<IllegalAccessException> { typed.invoke(owner, 25) }
            } finally {
                setIndexedAccessible(alias, false)
            }
            assertFailsWith<IllegalAccessException> { other.call(owner, 25) }
            assertFailsWith<IllegalAccessException> { typed.invoke(owner, 25) }
        }
    }

    @Test fun aWarmCanonicalReferenceNeedsNoOwnerReads() {
        val token = HostReferenceIndex.token
        val row = HostReferenceIndex.Row(27)
        val fn = indexedFunction(token)
        assertEquals(27, fn.call(row))
        val reads = HostReferenceIndex.reads
        repeat(5) {
            assertSame(fn, indexedFunction(token))
            assertEquals(27, indexedCallable(token).call(row))
        }
        assertEquals(reads, HostReferenceIndex.reads)
    }

    @Test fun registrySelectionAndDeclarationSelectionUseTheSameOwnerRead() {
        val scope = Isolated()
        val receiver = scope.instance(23)
        var reads = 0
        val property = object : PropertyReference0Impl(receiver, scope.owner, "value", "getValue()I", 0) {
            override fun getOwner() = super.getOwner().also { check(++reads == 1) { "Second property owner read" } }
        }
        assertEquals(23, indexedGetter0(property).call())
        assertEquals(1, reads)
        reads = 0
        val method = object : FunctionReferenceImpl(0, receiver, scope.owner, "read", "read()I", 0) {
            override fun getOwner() = super.getOwner().also { check(++reads == 1) { "Second function owner read" } }
        }
        assertEquals(23, indexedFunction(method).call())
        assertEquals(1, reads)
    }

    @Test fun aHostReferenceSubclassUsesItsPluginDeclarationLoader() {
        val scope = Isolated()
        val owner = scope.instance(17)
        val token = LocalReference(scope.owner)
        val plain = FunctionReferenceImpl(1, scope.owner, "read", "read()I", 0)
        assertSame(LocalReference::class.java.classLoader, ReflektIndex::class.java.classLoader)
        assertNotSame(LocalReference::class.java.classLoader, scope.owner.classLoader)
        val declaration = indexedFunction(plain)
        assertEquals(17, declaration.call(owner))
        assertSame<KFunction<*>>(declaration, indexedFunction(token))
        assertEquals(17, indexedCallable(token).call(owner))
    }

    @Test fun aPluginCachesItsCanonicalGetterOnlyInTheDeclaringRegistry() {
        val scope = Isolated()
        val row = scope.instance(23)
        val host = Registry.of(ReflektIndex::class.java).lookup
        val plugin = Registry.of(scope.owner).lookup
        val getter = assertNotNull(plugin.entry(scope.owner.kotlin)).details.functions.values.single { it.name == "alias" }
        val token = assertIs<HostReferenceIndex.PluginGetter>(getter.reference)
        assertSame<KCallable<*>>(getter, indexedCallable(token))
        val initial = token.hashes
        repeat(2) {
            assertSame<KCallable<*>>(getter, indexedCallable(token))
            assertEquals(23, indexedCallable(token).call(row))
            assertSame(getter, plugin.calls[token])
            assertNull(host.calls[token])
        }
        assertEquals(initial, token.hashes)
    }

    @Test fun aMissingOrNonJvmOwnerCannotBindToTheHostBySignature() {
        val owner = object : KDeclarationContainer by HostReferenceIndex.Row::class {}
        for (container in listOf(null, owner)) {
            val token = object : FunctionReferenceImpl(1, HostReferenceIndex.Row::class.java, "read", "read()I", 0) {
                override fun getOwner(): KDeclarationContainer? = container
            }
            assertSame<KFunction<*>>(token, indexedFunction(token))
            assertSame<KCallable<*>>(token, indexedCallable(token))
        }
    }

    @Test fun aHostPairUsesItsDeclaringLoaderWithoutLinkingEqualOrAbsentHandles() {
        val left = Isolated()
        val right = Isolated()
        val owner = left.instance(17)
        val other = right.instance(23)
        fun handle(name: String) = sharedFunctionReference(left.owner.kotlin, name, "$name(I)I", 2) as SharedFunction
        val equivalent = handle("plus")
        val missing = handle("missing")
        val thread = Thread.currentThread()
        val context = thread.contextClassLoader
        try {
            thread.contextClassLoader = right
            val method = assertIs<GeneratedFunction>(indexedFunction(equivalent))
            val canonical = assertIs<SharedFunction>(method.reference)
            assertSame(method, canonical.canonical)
            assertNotSame(canonical, equivalent)
            assertEquals(42, method.call(owner, 25))
            assertEquals(42, canonical.invoke(owner, 25))
            assertFailsWith<IllegalArgumentException> { canonical.invoke(other, 25) }
            assertSame(missing, indexedFunction(missing))
            for (handle in listOf(equivalent, missing)) {
                assertNull(handle.canonical)
                assertFailsWith<IllegalStateException> { handle.invoke(owner, 25) }
            }
        } finally {
            thread.contextClassLoader = context
        }
    }

    @Test fun equivalentJvmSignaturesStayInsideTheirDeclaringLoader() {
        val left = Isolated()
        val right = Isolated()
        val first = left.instance(17)
        val second = right.instance(23)
        val fromSibling = right.loadClass(LocalReference::class.java.name).getConstructor(Class::class.java)
            .newInstance(left.owner) as KFunction<*>
        val declared = object : FunctionReferenceImpl(1, left.owner, "read", "read()I", 0) {}
        val shared = sharedFunctionReference(left.owner.kotlin, "read", "read()I", 1)
        val lookup = assertNotNull(indexedEntry(left.owner.kotlin)).details
        val method = lookup.functions.values.single { it.name == "read" }
        val canonical = assertIs<SharedFunction>(method.reference)
        assertSame(method, canonical.canonical)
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

    @Test fun serializingAChildMethodCannotTransferTheGrantOrChangeItsOwner() {
        val left = Isolated()
        val right = Isolated()
        val first = left.instance(17)
        val second = right.instance(23)
        fun method(owner: Isolated) = assertIs<SharedFunction>(
            indexedEntry(owner.owner.kotlin)!!.details.functions.values.single { it.name == "read" }.reference
        )
        val target = method(left)
        val sibling = method(right)
        val thread = Thread.currentThread()
        val host = thread.contextClassLoader
        try {
            thread.contextClassLoader = right
            setIndexedAccessible(target, true)
            assertFailsWith<NotSerializableException> {
                ObjectOutputStream(ByteArrayOutputStream()).use { it.writeObject(target) }
            }
            assertTrue(indexedAccessible(target))
            assertFalse(indexedAccessible(sibling))
            assertEquals(17, target.invoke(first))
            assertEquals(23, indexedCallable(sibling).call(second))
            assertFailsWith<IllegalArgumentException> { target.invoke(second) }
        } finally {
            thread.contextClassLoader = host
        }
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
            // The service is inherited. Give its weak context scope a live class in this loader.
            val ambient = assertIs<LocalFallback>(Registry.of(right.owner).fallback)
            assertSame(ambient, fallback)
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
