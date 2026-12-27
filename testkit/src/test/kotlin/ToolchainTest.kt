package testkit

import kotlin.test.*

class ToolchainTest {
    private val compiler = "2.5.0"
    private val marker = "org.jetbrains.kotlin.jvm:org.jetbrains.kotlin.jvm.gradle.plugin:$compiler"
    private fun unavailable(coordinate: String) =
        "Plugin Repositories (could not resolve plugin artifact '$coordinate')"

    @Test fun retryOnlyKotlinMarkerTransfers() {
        assertTrue(isKotlinDownloadFailure(compiler, unavailable(marker)))
        assertTrue(isKotlinDownloadFailure(compiler, unavailable(marker.replace("jvm", "multiplatform"))))
        assertFalse(isKotlinDownloadFailure(compiler, unavailable("io.heapy.reflekt:io.heapy.reflekt.gradle.plugin:2.0.0-SNAPSHOT")))
        assertFalse(isKotlinDownloadFailure(compiler, unavailable(marker + "-missing")))
        assertFalse(isKotlinDownloadFailure(compiler, "e: $marker Cannot compile"))
        assertFalse(isKotlinDownloadFailure(compiler, "Reflekt plugin not found"))
    }

    @Test fun repeatedFailureIsFatal() {
        var count = 0
        val error = IllegalStateException(unavailable(marker))
        val thrown = assertFailsWith<IllegalStateException> {
            resolveKotlinPlugins(compiler, {}, { count++; throw error })
        }
        assertSame(error, thrown)
        assertEquals(3, count)
    }

    @Test fun waitOnlyAfterAFailedDownload() {
        val history = mutableListOf<Int>()
        var count = 0
        resolveKotlinPlugins(compiler, { history += it }) {
            if (++count == 1) error(unavailable(marker))
        }
        assertEquals(2, count)
        assertEquals(listOf(1), history)
        val invalid = assertFailsWith<IllegalStateException> {
            resolveKotlinPlugins(compiler, { fail() }) { error("Malformed Kotlin fixture") }
        }
        assertEquals("Malformed Kotlin fixture", invalid.message)
    }
}
