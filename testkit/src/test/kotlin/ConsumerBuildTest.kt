package testkit

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome
import org.gradle.testkit.runner.TaskOutcome.*
import kotlin.test.*

class ConsumerBuildTest {
    private val fixture = Consumer("graph")
    private val all = "local,primary,secondary"

    private fun build(
        label: String, expected: String, vararg args: String,
        dir: File = fixture.project, app: String = fixture.compiler, library: String = app,
        clean: Boolean = false,
    ): BuildResult {
        val tasks = if (clean) arrayOf(":app:clean", ":library:clean") else emptyArray()
        val result = fixture.run(
            label, "--parallel", "--build-cache", "--configuration-cache", "--configuration-cache-problems=fail",
            "-PlibraryCompiler=$library", *args, *tasks, ":app:run", ":library:compileKotlinJs", dir = dir, version = app,
        )
        result.expect(":app:run", SUCCESS)
        assertEquals("offline=${"--offline" in args} parallel=true", result.line("GRADLE"), label)
        assertEquals(expected, result.line("HANDLERS"))
        assertEquals(app.substringBeforeLast('.') + "/" + library.substringBeforeLast('.'), result.line("VERSIONS"))
        assertEquals(if (app == library) app else "2.5.0", result.line("STDLIB"))
        return result
    }

    private fun BuildResult.line(prefix: String) =
        output.lineSequence().single { it.startsWith("$prefix ") }.removePrefix("$prefix ")

    private fun BuildResult.expectGraph(
        app: TaskOutcome, library: TaskOutcome = app, appIndex: TaskOutcome = app,
        libraryIndex: TaskOutcome = library, js: TaskOutcome = library,
    ) {
        expect(":app:compileKotlin", app)
        expect(":app:indexReflekt", appIndex)
        expect(":library:compileKotlinJvm", library)
        expect(":library:indexJvmMainReflekt", libraryIndex)
        expect(":library:compileKotlinJs", js)
        expect(":library:jvmJar", if (library == UP_TO_DATE) UP_TO_DATE else SUCCESS)
    }

    private fun editLibrary(dir: File, value: String) {
        val file = dir.resolve("library/src/jvmMain/kotlin/Primary.kt")
        file.writeText(file.readText().replace("\"primary\"", "\"$value\""))
    }

    private fun outputs(dir: File): Map<String, String> = buildMap {
        val forbidden = setOf(fixture.project, dir).flatMap { listOf(it.canonicalPath, it.absolutePath, it.toURI().rawPath) }
        fun record(name: String, data: ByteArray) {
            val contents = data.toString(Charsets.UTF_8)
            assertFalse(forbidden.any { it in contents }, "Absolute checkout path in $name")
            put(name, java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)))
        }
        for (module in listOf("app", "library")) {
            for (root in listOf("classes/kotlin", "reflekt")) {
                val output = dir.resolve("$module/build/$root")
                check(output.isDirectory) { "Missing $output" }
                output.walkTopDown().filter(File::isFile).forEach { record(it.relativeTo(dir).invariantSeparatorsPath, it.readBytes()) }
            }
        }
        val library = dir.resolve("library/build/libs").listFiles()!!.single { it.extension == "jar" }
        ZipFile(library).use { jar ->
            jar.entries().asSequence().filterNot { it.isDirectory }.forEach {
                record("library.jar!/${it.name}", jar.getInputStream(it).use { stream -> stream.readBytes() })
            }
        }
    }

    @Test
    fun cacheAndInvalidation() {
        val first = build("first", all)
        first.expectGraph(SUCCESS)
        assertContains(first.output, "Configuration cache entry stored.")
        val baseline = outputs(fixture.project)
        val providers = first.line("PROVIDERS")
        val again = build("again", all)
        again.expectGraph(UP_TO_DATE)
        assertContains(again.output, "Configuration cache entry reused.")
        assertEquals(providers, again.line("PROVIDERS"))

        offlineAndClean(providers)
        relocationAndSelection(providers, baseline)
        compositeAndMixedVersions(providers, baseline)
    }

    private fun offlineAndClean(providers: String) {
        editLibrary(fixture.project, "other")
        val edited = build("edited", "local,other,secondary")
        edited.expectGraph(UP_TO_DATE, library = SUCCESS, libraryIndex = UP_TO_DATE, js = UP_TO_DATE)
        assertContains(edited.output, "Configuration cache entry reused.")
        assertEquals(providers, edited.line("PROVIDERS"))
        val restored = build("clean", "local,other,secondary", "--offline", clean = true)
        restored.expectGraph(FROM_CACHE)
        assertEquals(providers, restored.line("PROVIDERS"))
        fixture.project.resolve("app/src/main/kotlin/Extra.kt").writeText("""
            package app
            object Extra : sample.Handler { override fun handle() = "extra" }
        """.trimIndent())
        val changed = build("negative-clean", "extra,local,other,secondary", "--offline", clean = true)
        changed.expectGraph(SUCCESS, library = FROM_CACHE)
        assertNotEquals(providers, changed.line("PROVIDERS"))
    }

    private fun relocationAndSelection(providers: String, baseline: Map<String, String>) {
        val relocated = fixture.checkout("relocated")
        val moved = build("relocated", all, "--offline", dir = relocated)
        // The JS compiler path base changes. Both Reflekt indices and both JVM compilations must hit.
        moved.expectGraph(FROM_CACHE, js = SUCCESS)
        assertEquals(baseline, outputs(relocated))
        assertEquals(providers, moved.line("PROVIDERS"))
        val selected = build("selection", "local,primary", "--offline", "-PonlyPrimary=true", dir = relocated)
        selected.expectGraph(SUCCESS, appIndex = UP_TO_DATE, js = UP_TO_DATE)
        assertNotEquals(providers, selected.line("PROVIDERS"))
        val unselected = build("unselected", all, "--offline", dir = relocated)
        unselected.expectGraph(FROM_CACHE, appIndex = UP_TO_DATE, js = UP_TO_DATE)
        assertEquals(providers, unselected.line("PROVIDERS"))
        assertEquals(baseline, outputs(relocated))

        val browser = relocated.resolve("library/src/jsMain/kotlin/Browser.kt")
        browser.writeText(browser.readText().replace("browser", "new-browser"))
        build("js-edit", all, "--offline", dir = relocated).expectGraph(UP_TO_DATE, js = SUCCESS)
        val after = outputs(relocated)
        assertEquals(baseline.keys, after.keys)
        val changes = baseline.keys.filter { baseline[it] != after[it] }
        assertTrue(changes.isNotEmpty() && changes.all { it.startsWith("library/build/classes/kotlin/js/") }, changes.toString())
    }

    private fun compositeAndMixedVersions(providers: String, baseline: Map<String, String>) {
        val composite = fixture.checkout("included")
        val included = "-Pcomposite=true"
        val same = build("composite", all, included, dir = composite)
        same.expectGraph(FROM_CACHE, js = SUCCESS)
        assertEquals(providers, same.line("PROVIDERS"))
        val indices = baseline.filterKeys { "/build/reflekt/" in it }
        assertTrue(indices.isNotEmpty())
        assertEquals(indices, outputs(composite).filterKeys { "/build/reflekt/" in it })

        editLibrary(composite, "remote")
        val updated = build("composite-edited", "local,remote,secondary", included, "--offline", dir = composite)
        updated.expectGraph(UP_TO_DATE, library = SUCCESS, libraryIndex = UP_TO_DATE, js = UP_TO_DATE)
        assertEquals(providers, updated.line("PROVIDERS"))
        val other = if (fixture.compiler == "2.5.0") "2.4.21" else "2.5.0"
        val mixed = build("mixed", "local,remote,secondary", included, dir = composite, library = other)
        // A newer producer raises the consumer's stdlib. A producer downgrade leaves its classpath unchanged.
        val app = if (other == "2.5.0") SUCCESS else UP_TO_DATE
        mixed.expectGraph(app, library = SUCCESS, appIndex = UP_TO_DATE)
        assertEquals(providers, mixed.line("PROVIDERS"))
        val switched = build("switched", "local,remote,secondary", included, dir = composite, app = other)
        switched.expectGraph(SUCCESS, library = UP_TO_DATE)
        assertEquals(providers, switched.line("PROVIDERS"))
        build("mixed-offline", "local,remote,secondary", included, "--offline", dir = composite, app = other)
            .expectGraph(UP_TO_DATE)
    }
}
