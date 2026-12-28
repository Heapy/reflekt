package testkit

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.util.spi.ToolProvider
import javax.xml.xpath.XPathFactory
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome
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

    @Test
    fun compilerSettingsInvalidateTheSameSources() {
        val consumer = Consumer("adapters")
        fun compile(label: String, report: Boolean, direct: Boolean, index: TaskOutcome, vararg options: String) {
            val result = consumer.run(label, "run", "--info", "--no-build-cache", "-PuseFull=false",
                "-PuseLite=false", *options)
            result.expect(":compileKotlin", SUCCESS)
            result.expect(":indexReflekt", index)
            result.expect(":run", SUCCESS)
            result.verifySnapshots(false, false)
            assertContains(result.output, "ADAPTERS ${consumer.compiler} full=false lite=false")
            val reports = result.output.lineSequence().count { "Reflekt compilation report: calls=" in it }
            assertEquals(if (report) 1 else 0, reports, label)
            checkDirectCall(consumer.project, direct)
        }

        compile("baseline", false, true, SUCCESS)
        // Changing diagnostics alone preserves the index input. Changing the lowering changes bytecode.
        compile("report", true, true, UP_TO_DATE, "--offline", "-Pstrategy=REPORT")
        compile("no-direct", true, false, SUCCESS, "--offline", "-Pstrategy=REPORT", "-PskipDirect=true")
        compile("restored", false, true, SUCCESS, "--offline")
    }

    private fun checkDirectCall(project: File, direct: Boolean) {
        val type = project.resolve("build/classes/kotlin/main/consumer/MainKt.class")
        val code = StringWriter()
        val out = PrintWriter(code)
        val javap = ToolProvider.findFirst("javap").orElseThrow()
        assertEquals(0, javap.run(out, out, "-c", "-p", type.absolutePath))
        val body = code.toString().substringAfter("boolean accepts(java.lang.Object);", "")
            .substringBefore("\n  public")
        assertContains(body, "ireturn")
        assertEquals(direct, Regex("""instanceof\s+#\d+\s+// class consumer/Item""").containsMatchIn(body), body)
        assertEquals(!direct, "kotlin/reflect/KClass.isInstance:" in body, body)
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
