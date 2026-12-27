package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.recognition.*
import io.heapy.reflekt.plugin.resolution.*
import kotlin.test.*

class ReflectionResolverTest {
    private val registry = OperationRegistry.entries

    @Test fun aNativeLiteDependencyDoesNotRequireTheAdapter() {
        val operation = registry.first { it.surface == Surface.LITE && it.rule is Rule.Helper }
        val result = ReflectionResolver(true) { false }.resolve(operation, classReceiver = true)
        assertContains(assertIs<Resolution.Fallback>(result.resolution).reason, "lite.set(true)")
    }

    @Test fun strictAllowsStandardCallsAndCatalogQueries() {
        for (operation in registry) {
            val result = ReflectionResolver(true).resolve(operation, classReceiver = true)
            assertEquals(operation.rule == Rule.Unsupported, result.resolution == Resolution.Unsupported)
            if (operation.rule == Rule.Catalog || operation.rule == Rule.Standard) assertNull(result.resolution.risk)
        }
    }

    @Test fun referencesWithoutBodiesDoNotClaimGeneratedCoverage() {
        val property = registry.single { it.surface == Surface.KOTLIN && it.signature.name == "isData" }
        val resolver = ReflectionResolver(true)
        assertIs<Resolution.Indexed>(resolver.resolve(property, classReceiver = true).resolution)
        assertIs<Resolution.Fallback>(resolver.reference(property).resolution)
        assertEquals(Resolution.Unsupported, resolver.reference(property.copy(rule = Rule.Unsupported)).resolution)
    }

    @Test fun adapterReferencesHaveExactlyTheSameRouteAsTheirOrdinaryCalls() {
        val installed = ReflectionResolver(true)
        val missing = ReflectionResolver(true) { false }
        val lite = registry.filter { it.surface == Surface.LITE }
        val members = lite.filter { it.rule == Rule.Adapter || it.rule is Rule.ClassQuery }
        assertTrue(members.any { it.rule == Rule.Adapter } && members.any { it.rule is Rule.ClassQuery })
        for (operation in members) {
            val call = installed.resolve(operation, classReceiver = true)
            assertIs<Resolution.Indexed>(call.resolution)
            assertEquals(call, installed.reference(operation))
            assertFalse(call.needsBridge)
            assertContains(assertIs<Resolution.Fallback>(missing.reference(operation).resolution).reason, "lite.set(true)")
        }
        val helper = lite.first { it.rule is Rule.Helper }
        assertTrue(installed.resolve(helper, classReceiver = true).needsBridge)
        assertIs<Resolution.Fallback>(installed.reference(helper).resolution)
    }

    @Test fun hierarchyChecksUseTheInstalledClassesWithoutReflectionFallback() {
        for (name in listOf("cast", "safeCast", "isSubclassOf", "isSuperclassOf")) {
            val operation = registry.single { it.signature.container == "kotlin.reflect.full" && it.signature.name == name }
            val enabled = ReflectionResolver(true).resolve(operation, classReceiver = true)
            assertEquals(Resolution.Indexed(mayFallback = false), enabled.resolution)
            assertNull(enabled.resolution.risk)
            assertIs<Resolution.Fallback>(ReflectionResolver(false).resolve(operation, classReceiver = true).resolution)
        }
    }

    @Test fun stdlibOperationsStayAvailableWithoutFullOrRewriting() {
        val standard = registry.filter { it.signature.container == Surface.KOTLIN.namespace }
        assertEquals(listOf("cast", "javaType", "safeCast", "typeOf"), standard.map { it.signature.name }.sorted())
        for (rewriting in listOf(false, true)) for (operation in standard) {
            val result = ReflectionResolver(rewriting).resolve(operation, classReceiver = false)
            assertEquals(Resolution.Standard, result.resolution)
            assertFalse(result.needsBridge)
        }
    }

    @Test fun diagnosticsDescribeTheSameDecisionAsTheRewrite() {
        val enabled = ReflectionResolver(true)
        val disabled = ReflectionResolver(false)
        val operation = registry.single { it.surface == Surface.KOTLIN && it.signature.name == "starProjectedType" }
        val classQuery = enabled.resolve(operation, classReceiver = true).resolution
        assertIs<Resolution.Indexed>(classQuery)
        assertNotNull(classQuery.risk)
        val classifier = enabled.resolve(operation, classReceiver = false).resolution
        assertIs<Resolution.Fallback>(classifier)
        assertContains(classifier.reason, "KClass")
        val off = disabled.resolve(operation, classReceiver = true).resolution
        assertIs<Resolution.Fallback>(off)
        assertContains(off.reason, "disabled")
        val unknown = enabled.resolve(operation.copy(rule = Rule.Unsupported), classReceiver = true)
        assertEquals(Resolution.Unsupported, unknown.resolution)
        assertNotNull(unknown.resolution.risk)
    }
}
