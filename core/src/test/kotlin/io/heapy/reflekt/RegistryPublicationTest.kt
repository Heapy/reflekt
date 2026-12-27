package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.Registry
import io.heapy.reflekt.platform.PlatformFallback
import java.net.URL
import java.util.Collections
import java.util.Enumeration
import kotlin.test.*

class RegistryPublicationTest {
    private val indexes = "META-INF/services/" + ReflektIndex::class.java.name
    private val fallbacks = "META-INF/services/" + PlatformFallback::class.java.name

    private class Services : ClassLoader(ReflektIndex::class.java.classLoader) {
        var onRead: (String) -> Unit = {}
        var legacy: URL? = null

        override fun getResource(name: String): URL? =
            if (name == IndexFormat.LEGACY_SERVICE) legacy else super.getResource(name)

        override fun getResources(name: String): Enumeration<URL> {
            onRead(name)
            return Collections.emptyEnumeration()
        }
    }

    private fun exercise(block: (Registry.Scope, Services) -> Unit) {
        val thread = Thread.currentThread()
        val parent = thread.contextClassLoader
        val loader = Services()
        try {
            thread.contextClassLoader = loader
            val registry = Registry.context()
            assertSame(loader, registry.loader)
            block(registry, loader)
        } finally {
            thread.contextClassLoader = parent
        }
    }

    @Test fun staleServiceNameCannotSilentlyRemoveADependency() = exercise { registry, loader ->
        loader.legacy = java.io.File("old-library.jar").toURI().toURL()
        val failure = assertFailsWith<IllegalArgumentException> { registry.lookup }
        assertContains(failure.message.orEmpty(), "old-library.jar")
        assertContains(failure.message.orEmpty(), "index format mismatch")
        loader.legacy = null
        assertSame(registry.lookup, registry.lookup)
    }

    @Test fun providerDiscoveryCannotRecursivelyPublishAnotherLookup() = exercise { registry, loader ->
        var attempts = 0
        loader.onRead = { if (it == indexes && ++attempts == 1) registry.lookup }
        assertFailsWith<IllegalStateException> { registry.lookup }
        assertSame(registry.lookup, registry.lookup)
        assertEquals(2, attempts)
    }

    @Test fun nestedFallbackCanDiscoverProvidersButCannotCycleBackIntoItself() = exercise { registry, loader ->
        var attempts = 0
        loader.onRead = {
            if (it == fallbacks && ++attempts == 1) registry.lookup
            if (it == indexes) registry.fallback
        }
        assertFailsWith<IllegalStateException> { registry.fallback }
        assertNull(registry.fallback)
        assertNull(registry.fallback)
        assertSame(registry.lookup, registry.lookup)
        assertEquals(2, attempts)
    }

    @Test fun aThrowingServiceLookupCanRetryWithoutReplacingTheRegistry() = exercise { registry, loader ->
        val failure = IllegalArgumentException("broken service list")
        loader.onRead = { if (it == indexes) throw failure }
        assertSame(failure, assertFailsWith<IllegalArgumentException> { registry.lookup })
        loader.onRead = {}
        assertSame(registry, Registry.context())
        assertSame(registry.lookup, registry.lookup)
    }
}
