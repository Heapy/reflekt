package testkit

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.gradle.testkit.runner.TaskOutcome.*
import kotlin.test.*

class CompilerCacheTest {
    private val source = File(System.getProperty("producerSources"))
    private val workspace = File(System.getProperty("workspace")).apply { mkdirs() }
    private val home = workspace.resolve("producer-home")
    private val compiler = System.getProperty("compiler")
    private val root = Files.createTempDirectory(workspace.toPath(), "producer-$compiler-").toFile()
    private val generate = ":reflekt-compiler:generateEntryPointSource"
    private val artifact = ":reflekt-compiler:k250Jar"

    private fun checkout(name: String): File = root.resolve(name).apply {
        val scripts = listOf("compiler", "core", "runtime", "dsl", "lite", "fallback", "gradle-plugin")
        for (dir in scripts) source.resolve("$dir/build.gradle.kts").copyTo(resolve("$dir/build.gradle.kts"))
        for (path in listOf("gradle.properties", "settings.gradle.kts", "build.gradle.kts", "gradle",
            "compiler/src", "compiler/shared", "shared")) {
            source.resolve(path).copyRecursively(resolve(path))
        }
        resolve("settings.gradle.kts").appendText("\nbuildCache { local { directory = file(\"../cache\") } }\n")
    }

    private fun prepare() {
        val project = root.resolve("compiler-toolchain").apply { mkdirs() }
        for (script in listOf("settings.gradle.kts", "build.gradle.kts")) {
            project.resolve(script).writeText(pluginRequests(source.resolve(script).readText()))
        }
        // Share the producer's daemon limits without its build properties or cache settings.
        val jvm = source.resolve("gradle.properties").readLines().filter { it.startsWith("org.gradle.jvmargs=") }
        project.resolve("gradle.properties").writeText(jvm.joinToString("\n"))
        preparePlugins(home, project)
    }

    private fun build(label: String, project: File, vararg args: String) =
        runInTestKit(home, project, root.resolve("$label.log"), "--build-cache",
            "--configuration-cache", "--configuration-cache-problems=fail", *args)

    private fun checkJar(project: File): File {
        val jar = project.resolve("compiler/build/libs").listFiles()!!.single { it.extension == "jar" }
        ZipFile(jar).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            val classes = names.filterNot { it.startsWith("META-INF/") }.filter { it.endsWith(".class") }
            val expected = listOf("DevKitEntryPoint", "DevKitEntryPoint\$EntryPointClassLoader", "DevKitProcessor", "DevKitRegistrar")
            assertEquals(expected.map { "io/heapy/reflekt/$it.class" }.sorted(), classes.sorted())
            for (target in listOf("2.4.21", "2.5.0")) {
                val path = "META-INF/kotlin/plugin/io.heapy.reflekt/versions/$target"
                assertContains(names, "$path/io/heapy/reflekt/plugin/Registrar.class")
                assertContains(names, "$path/io/heapy/reflekt/plugin/Options.class")
                assertFalse(names.any { it.startsWith("$path/org/jetbrains/reflekt/") })
            }
        }
        return jar
    }

    @Test
    fun pluginIdChangeDoesNotPoisonRelocatedCache() {
        prepare()
        val project = checkout("original")
        build("previous", project, "-Pkotlin.compiler.plugin.devkit.pluginId=org.jetbrains.reflekt", generate)
            .expect(generate, SUCCESS)
        build("changed", project, artifact).expect(generate, SUCCESS)
        val repeat = build("repeat", project, artifact)
        repeat.expect(generate, UP_TO_DATE)
        assertContains(repeat.output, "Configuration cache entry reused.")

        val other = checkout("relocated")
        val restored = build("restored", other, artifact)
        restored.expect(generate, FROM_CACHE)
        restored.expect(":reflekt-compiler:compileEntryPointKotlinK250", FROM_CACHE)
        assertEquals(-1L, Files.mismatch(checkJar(project).toPath(), checkJar(other).toPath()))
    }
}
