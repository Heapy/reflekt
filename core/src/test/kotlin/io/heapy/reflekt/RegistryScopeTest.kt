@file:JvmName("ScopeFacade")

package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.*
import io.heapy.reflekt.invocation.Arguments
import io.heapy.reflekt.model.*
import io.heapy.reflekt.platform.PlatformFallback
import java.lang.management.ManagementFactory
import java.lang.ref.WeakReference
import java.net.URL
import java.util.Collections
import java.util.Enumeration
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.coroutines.Continuation
import kotlin.reflect.*
import kotlin.test.*

open class ScopeBase
class ScopeSubject : ScopeBase()
interface UnlistedMarker
class UncertainSubject : UnlistedMarker
annotation class ScopeAnnotation(val target: KClass<*> = ScopeSubject::class)
fun scopeValue(): Class<*> = ScopeSubject::class.java

class ParentContribution : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION
    override fun register(sink: IndexSink) {
        sink.addType(ParentContribution::class, "", "", null, 0, null) {}
    }
}

class ChildContribution : ReflektIndex {
    override fun formatVersion() = IndexFormat.VERSION
    override fun register(sink: IndexSink) {
        sink.addType(ScopeBase::class, "", "", null, CLASS_OPEN, null) {
            it.typeParameters(emptyList())
            it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
        }
        sink.addType(ScopeSubject::class, "", "", null, CLASS_LINK_MEMBERS or CLASS_FINAL, null) {
            it.supertypes(listOf(typeOf<ScopeBase>()))
            it.complete(COMPLETE_DECLARED_FUNCTIONS or COMPLETE_DECLARED_PROPERTIES)
        }
        sink.addType(UncertainSubject::class, "", "", null, CLASS_LINK_MEMBERS or CLASS_MARKER_INTERFACES, null) {
            it.supertypes(listOf(typeOf<UnlistedMarker>()))
            it.complete(COMPLETE_FUNCTIONS or COMPLETE_PROPERTIES)
        }
        sink.addType(ScopeAnnotation::class, "", "", null, CLASS_FINAL, null) {
            it.annotationDefaults { name -> if (name == "target") ScopeSubject::class else null }
        }
        sink.addFunction(::scopeValue, "scope.Tag", typeOf<() -> Class<*>>(), {}, true, true)
    }
}

class ScopeFallback : PlatformFallback {
    override fun classValue(type: KClass<*>, operation: ClassOperation) = error("Unexpected $operation")
    override fun isSubtype(type: KType, other: KType) = error("Unexpected subtype lookup")
    override fun createType(
        classifier: KClassifier, arguments: List<KTypeProjection>, nullable: Boolean, annotations: List<Annotation>,
    ) = error("Unexpected type construction")
    override fun <A : Annotation> annotations(element: KAnnotatedElement, annotation: KClass<A>) = error("Unexpected annotations")
    override fun accessible(reference: KCallable<*>) = error("Unexpected grant lookup")
    override fun setAccessible(reference: KCallable<*>, value: Boolean) = error("Unexpected grant")
    override suspend fun <R> callSuspend(reference: KCallable<R>, args: Array<out Any?>) = error("Unexpected invocation")
    override suspend fun <R> callSuspendBy(reference: KCallable<R>, args: Map<KParameter, Any?>) = error("Unexpected invocation")
    override fun invokeInherited(reference: KFunction<*>, args: Arguments, completion: Continuation<Any?>?) =
        error("Unexpected inherited call")
}

private val runtimeLoader = ReflektIndex::class.java.classLoader

internal open class ScopeClasses(parent: ClassLoader, private vararg val local: String) : ClassLoader(parent) {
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
}

private class ScopeLoader(
    parent: ClassLoader = runtimeLoader,
    private val useFallback: Boolean = true,
) : ScopeClasses(
    parent, ChildContribution::class.java.name, ScopeBase::class.java.name, ScopeSubject::class.java.name,
    UncertainSubject::class.java.name, ScopeAnnotation::class.java.name, "io.heapy.reflekt.ScopeFacade",
) {
    override fun getResources(name: String): Enumeration<URL> = when (name) {
        "META-INF/services/${ReflektIndex::class.java.name}" -> parent.getResources("scopes/$name")
        "META-INF/services/${PlatformFallback::class.java.name}" ->
            if (useFallback) parent.getResources("scopes/$name") else Collections.emptyEnumeration()
        else -> super.getResources(name)
    }

    val subject get() = loadClass(ScopeSubject::class.java.name)
    val uncertain get() = loadClass(UncertainSubject::class.java.name)
}

private fun <T> withContext(loader: ClassLoader?, action: () -> T): T {
    val thread = Thread.currentThread()
    val saved = thread.contextClassLoader
    return try {
        thread.contextClassLoader = loader
        action()
    } finally {
        thread.contextClassLoader = saved
    }
}

private class WrappedType<T : Any>(private val source: KClass<T>) : KClass<T> by source {
    override fun equals(other: Any?) = source == other
    override fun hashCode() = source.hashCode()
}

/** A fresh registry tests installation without mutating the process-wide registry or resetting its state. */
class InstallationProbe(private val first: RegistryScopeTest.First) : Runnable {
    override fun run() {
        val primary = Registry.of(ReflektIndex::class.java)
        val thread = Thread.currentThread()
        val saved = thread.contextClassLoader
        try {
            thread.contextClassLoader = javaClass.classLoader
            if (first == RegistryScopeTest.First.PRIMARY) {
                val published = primary.lookup
                assertSame(ReflektIndex::class.java, published.discoveryAnchor)
                assertFailsWith<IllegalStateException> { installReflektIndex(ParentContribution()) }
                assertSame(published, primary.lookup)
            } else if (first == RegistryScopeTest.First.CHILD) {
                val child = Registry.context()
                assertNotSame(primary, child)
                assertFailsWith<IllegalStateException> { installReflektIndex(ParentContribution()) }
                assertSame(child, Registry.context())
            } else {
                val provider = ParentContribution()
                installReflektIndex(provider)
                assertFailsWith<IllegalStateException> { installReflektIndex() }
                assertSame(primary, Registry.context())
                assertSame(primary, Registry.of(javaClass))
                assertEquals(setOf<KClass<*>>(ParentContribution::class), catalog.types.keys)
                assertSame(catalog.types.getValue(ParentContribution::class), indexedEntry(ParentContribution::class))
            }
        } finally {
            thread.contextClassLoader = saved
        }
    }
}

class RegistryScopeTest {
    enum class First { PRIMARY, CHILD, INSTALL }
    private class FreshType

    @Test fun primaryClassesAndPublishedProviderOwnersBypassTheChildScan() {
        val primary = Registry.of(String::class.java)
        val child = withContext(ScopeLoader()) { Registry.context() }
        val anchor = assertNotNull(child.lookup.discoveryAnchor)
        // A missing anchor would recreate the child under Registry's monitor on the first typed query.
        val query = FutureTask {
            assertSame(child, Registry.of(anchor))
            assertSame(primary, Registry.of(FreshType::class.java))
            assertSame(primary, withContext(runtimeLoader) { Registry.context() })
        }
        val worker = Thread(query).apply { isDaemon = true }
        val threads = ManagementFactory.getThreadMXBean()
        synchronized(Registry) {
            worker.start()
            val deadline = System.nanoTime() + SECONDS.toNanos(5)
            while (!query.isDone && System.nanoTime() < deadline) {
                if (worker.state == Thread.State.BLOCKED) {
                    val blocked = threads.getThreadInfo(worker.id)
                    if (blocked?.lockOwnerId == Thread.currentThread().id &&
                        blocked.lockInfo?.identityHashCode == System.identityHashCode(Registry)) {
                        fail("A published scope waited for the child registry monitor")
                    }
                }
                Thread.sleep(1)
            }
            assertTrue(query.isDone, "Published scope lookup did not finish")
        }
        query.get()
    }

    @Test fun lookupPrunesAClearedChildBeforeReusingALiveSibling() {
        synchronized(Registry) {
            val expired = withContext(ScopeLoader()) { Registry.context() }
            val live = withContext(ScopeLoader()) { Registry.context() }
            val field = Registry::class.java.getDeclaredField("children")
            check(field.trySetAccessible())
            val rows = assertIs<List<*>>(field.get(Registry))
            val expiredRow = rows.filterIsInstance<WeakReference<*>>().single { it.get() === expired }
            val liveRow = rows.filterIsInstance<WeakReference<*>>().single { it.get() === live }

            // Drive the same state as weak-reference processing without requiring a GC in the test JVM.
            expiredRow.clear()
            assertNull(expiredRow.get())
            assertTrue(expiredRow in rows)
            assertSame(live, withContext(live.loader) { Registry.context() })
            assertFalse(expiredRow in rows)
            assertTrue(liveRow in rows)
            assertSame(live, liveRow.get())
        }
    }

    @Test fun installationIsExclusiveAndMustPrecedeChildDiscovery() {
        for (first in First.entries) {
            val name = InstallationProbe::class.java.name
            val loader = ScopeClasses(
                runtimeLoader, name, Registry::class.java.name, "io.heapy.reflekt.index.IndexKt",
                "io.heapy.reflekt.index.InstalledClasses",
            )
            val instance = loader.loadClass(name).getConstructor(First::class.java).newInstance(first)
            (instance as Runnable).run()
        }
    }

    @Test fun startupAndUnrelatedLoadersUseThePrimaryScope() {
        val primary = Registry.of(ReflektIndex::class.java)
        assertSame(primary, Registry.of(String::class.java))
        assertSame(primary, Registry.of(java.sql.Date::class.java))
        val unrelated = object : ClassLoader(null) {}
        for (loader in listOf(null, runtimeLoader, unrelated, object : ClassLoader(unrelated) {})) {
            withContext(loader) {
                assertSame(primary, Registry.context())
                assertSame(ReflektIndex::class.java, lookup.discoveryAnchor)
                assertSame(primary.lookup.all, catalog)
                assertNotNull(catalog.types.keys.firstOrNull())
                assertNull(primary.fallback)
                assertFailsWith<UnsupportedOperationException> { fallback }
            }
        }
        assertFailsWith<IllegalStateException> { installReflektIndex(ParentContribution()) }
        assertNull(primary.lookup.entry(ParentContribution::class))
    }

    @Test fun discoveryUsesALocalAnchorAndTypedOperationsFollowTheOwnerAcrossContexts() {
        val owner = ScopeLoader(object : ClassLoader(runtimeLoader) {})
        val other = ScopeLoader()
        val context = withContext(owner) { Registry.context() }
        val contributor = owner.loadClass(ChildContribution::class.java.name)
        assertSame(contributor, context.lookup.discoveryAnchor)
        assertSame(context, Registry.of(contributor))
        assertSame(context, Registry.of(owner.subject))
        assertSame(context, withContext(owner) { Registry.context() })
        val entry = assertNotNull(context.lookup.entry(owner.subject.kotlin))
        assertEquals(CLASS_FINAL or CLASS_LINK_MEMBERS, entry.modifiers.bits)
        assertNotNull(context.lookup.entry(ParentContribution::class))
        withContext(other) {
            assertNotSame(context, Registry.context())
            assertNotSame(context.lookup, lookup)
            assertNull(lookup.entry(owner.subject.kotlin))
            assertSame(entry, indexedEntry(owner.subject.kotlin))
            assertTrue(entry.details.completeness.members)
            val own = indexedCatalog(owner.subject)
            assertSame(context.lookup.all, own)
            assertNotSame(catalog, own)
            val function = own.functions.single()
            assertEquals(listOf("scope.Tag"), function.annotations)
            val facade = owner.loadClass("io.heapy.reflekt.ScopeFacade")
            val reference = assertNotNull(indexedFacade(facade)).single()
            assertSame(function.function, reference)
            assertSame(owner.subject, (reference as Function0<*>)())
            assertNull(indexedFacade(owner.subject))
            val annotation = owner.loadClass(ScopeAnnotation::class.java.name)
            val defaults = assertNotNull(annotationDefaults(annotation.kotlin))
            assertEquals(owner.subject.kotlin, defaults("target"))
            assertNull(defaults("removed"))
            assertNull(annotationDefaults(owner.subject.kotlin))
            assertNull(annotationDefaults(String::class))
            val wrapped = WrappedType(other.subject.kotlin)
            assertSame(catalog.types.getValue(other.subject.kotlin), indexedEntry(wrapped))
        }
    }

    @Test fun fallbackAndMarkerUncertaintyDependOnTheOwnerRatherThanAmbientAvailability() {
        val owner = ScopeLoader()
        val other = ScopeLoader()
        val absent = ScopeLoader(useFallback = false)
        val local = assertIs<ScopeFallback>(Registry.of(owner.subject).fallback)
        withContext(other) {
            val ambient = assertIs<ScopeFallback>(fallback)
            assertNotSame(local, ambient)
            assertSame(local, fallback(owner.subject.kotlin))
            assertSame(ambient, fallback(WrappedType(owner.subject.kotlin)))
            assertSame(ambient, fallback(absent.subject.kotlin))
            val members = assertNotNull(indexedEntry(absent.uncertain.kotlin)).members
            assertNotNull(members.select(ClassOperation.MEMBERS))
        }
        withContext(absent) {
            assertFailsWith<UnsupportedOperationException> { fallback }
            assertSame(local, fallback(owner.subject.kotlin))
            val members = assertNotNull(indexedEntry(owner.uncertain.kotlin)).members
            assertNull(members.select(ClassOperation.MEMBERS))
            assertNotNull(members.select(ClassOperation.DECLARED_MEMBERS))
            assertNotNull(assertNotNull(indexedEntry(owner.subject.kotlin)).members.select(ClassOperation.MEMBERS))
        }
    }
}
