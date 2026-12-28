package testkit

import java.io.File
import java.nio.file.Files
import javax.xml.xpath.XPathFactory
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome.SUCCESS
import org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE
import kotlin.test.Test
import org.xml.sax.InputSource
import kotlin.test.assertContains
import kotlin.test.assertEquals

class PublishedAdaptersTest {
    @Test
    fun publishedPluginWiresIndependentProviders() {
        val consumer = Consumer("adapters")
        fun verify(full: Boolean, lite: Boolean, recompile: Boolean) {
            val result = consumer.run(
                "full-$full-lite-$lite", "run", "--no-build-cache", "-PuseFull=$full", "-PuseLite=$lite",
            )
            val outcome = if (recompile) SUCCESS else UP_TO_DATE
            result.expect(":compileKotlin", outcome)
            result.expect(":indexReflekt", outcome)
            result.expect(":run", SUCCESS)
            result.verifySnapshots(full, lite)
            assertContains(result.output, "ADAPTERS ${consumer.compiler} full=$full lite=$lite")
        }
        verify(full = false, lite = false, recompile = true)
        verify(full = true, lite = false, recompile = false)
        verify(full = true, lite = true, recompile = true)
        verify(full = false, lite = true, recompile = false)
    }

    /** A passing application built with an older cached SNAPSHOT is not evidence for the current plugin. */
    private fun BuildResult.verifySnapshots(full: Boolean, lite: Boolean) {
        val version = System.getProperty("reflektVersion")
        val group = File(System.getProperty("fixtureRepository"), "io/heapy/reflekt")
        val jars = output.lineSequence().filter { it.startsWith("PUBLISHED ") }.map { File(it.removePrefix("PUBLISHED ")) }
        val modules = jars.map { jar ->
            val module = jar.name.removeSuffix("-$version.jar")
            val dir = group.resolve("$module/$version")
            val revision = dir.resolve("maven-metadata.xml").inputStream().use {
                XPathFactory.newInstance().newXPath().evaluate(
                    "/metadata/versioning/snapshotVersions/snapshotVersion[not(classifier) and extension='jar']/value",
                    InputSource(it),
                )
            }
            val published = dir.resolve("$module-$revision.jar")
            assertEquals(-1L, Files.mismatch(published.toPath(), jar.toPath()), "Stale publication: $jar")
            module
        }.toList()
        val required = buildList {
            addAll(listOf("reflekt-gradle-plugin", "reflekt-runtime", "reflekt-core"))
            add(modules.single { it.startsWith("reflekt-compiler-") })
            if (full) add("reflekt-fallback")
            if (lite) add("reflekt-lite")
        }
        assertEquals(required.sorted(), modules.sorted())
    }
}
