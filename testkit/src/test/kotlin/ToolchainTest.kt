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

    @Test fun retryPublicRateLimitDuringTransitiveResolution() {
        for (host in listOf("repo.maven.apache.org", "maven-central.storage-download.googleapis.com")) {
            val url = "https://$host/maven2/org/jetbrains/kotlin/kotlin-tooling-core/"
            val waits = mutableListOf<Int>()
            var count = 0
            resolveKotlinPlugins(compiler, { waits += it }) {
                if (++count < 3) error("Could not GET '$url'.\n > Received status code 429 from server: Too Many Requests")
            }
            assertEquals(3, count)
            assertEquals(listOf(1, 2), waits)
        }
    }

    @Test fun retryDoesNotHideScriptErrorsOrOtherRepositories() {
        val public = "https://repo.maven.apache.org/maven2/"
        val transfer = "Could not GET '${public}x.pom'. Received status code 429 from server: Too Many Requests"
        val markerLimit = "HTTP 429: ${public}x.pom\n" + unavailable(marker)
        val forbidden = "Could not GET 'https://example.invalid/x'. Received status code 403 from server: Forbidden"
        for (message in listOf(
            "$transfer\n$forbidden",
            "$forbidden\n$transfer",
            "$transfer\nHTTP 429: https://example.invalid/x.pom",
            "$markerLimit\nHTTP 403: ${public}x.pom",
            "$markerLimit\nHTTP 429: https://example.invalid/x.pom",
            "$markerLimit\n$forbidden",
            "$transfer\ne: compilation error",
            "$transfer\n> Task :help FAILED",
            "HTTP 429: https://example.invalid/\nSearched: $public\n" + unavailable(marker),
            "e: build.gradle.kts:12: Unresolved reference\n" + unavailable(marker),
            "Tried $public\nCould not GET 'https://example.invalid/'. Received status code 429 from server: Too Many Requests",
            "Could not GET 'https://example.invalid/'. Received status code 429 from server: Too Many Requests",
            "Could not GET '$public'. Received status code 404 from server: Not Found",
            "Failed to get resource: GET. [HTTP 429: $public]\nCompilation error",
        )) {
            val error = IllegalStateException(message)
            assertSame(error, assertFailsWith<IllegalStateException> {
                resolveKotlinPlugins(compiler, { fail("Unexpected retry: $message") }) { throw error }
            })
        }
    }

    @Test fun producerMarkerAndTransitiveThrottlingAreBounded() {
        val url = "https://plugins.gradle.org/m2/org/jetbrains/kotlin/compiler/plugin/devkit/"
        val plugin = "org.jetbrains.kotlin.compiler.plugin.devkit"
        val failure = IllegalStateException("HTTP 429: $url\n" + unavailable("$plugin:$plugin.gradle.plugin:1.0"))
        var calls = 0
        val waits = mutableListOf<Int>()
        assertSame(failure, assertFailsWith<IllegalStateException> {
            resolveKotlinPlugins(null, { waits += it }) { calls++; throw failure }
        })
        assertEquals(3, calls)
        assertEquals(listOf(1, 2), waits)
    }

    @Test fun producerPreparesOnlyDeclaredExternalPluginVersions() {
        val script = """
            plugins {
                base
                id("org.jetbrains.dokka") version "1.2.3"
                kotlin("multiplatform") version "4.5.6-RC" apply false
            }
            apply(from = "other.gradle.kts")
        """.trimIndent()
        val expected = """
            plugins {
                id("org.jetbrains.dokka") version "1.2.3" apply false
                kotlin("multiplatform") version "4.5.6-RC" apply false
            }
        """.trimIndent()
        assertEquals(expected, pluginRequests(script.replace("\n", "\r\n")).trim())
        assertEquals(expected.replace("1.2.3", "7.8.9"), pluginRequests(script.replace("1.2.3", "7.8.9")).trim())
        for (invalid in listOf(
            script.replace("org.jetbrains.dokka", "io.heapy.reflekt"),
            script.replace("base", "apply(from = \"local.gradle.kts\")"),
            "plugins {\n    base\n}",
            "apply(from = \"other.gradle.kts\")",
        )) assertFailsWith<IllegalArgumentException> { pluginRequests(invalid) }
    }

    @Test fun isolatedHomeDoesNotInheritBuildFlagsOrReadOnlyDependencies() {
        val parent = mapOf("GRADLE_USER_HOME" to "ambient", "GRADLE_RO_DEP_CACHE" to "artifacts",
            "GRADLE_OPTS" to "-Doverride", "JAVA_HOME" to "jdk")
        val isolated = isolatedEnvironment("dedicated", parent)
        assertEquals(mapOf("GRADLE_USER_HOME" to "dedicated", "JAVA_HOME" to "jdk"), isolated)
        assertEquals("ambient", parent["GRADLE_USER_HOME"])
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
