package testkit

import java.io.File
import java.nio.file.Files
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import kotlin.test.assertEquals

/** Uses the wrapper's Gradle installation and a separate home. No plugin-under-test classpath. */
internal class Consumer(private val fixture: String) {
    val compiler: String = System.getProperty("compiler")
    private val source = File(System.getProperty("fixtures"))
    private val workspace = File(System.getProperty("workspace")).apply { mkdirs() }
    private val home = workspace.resolve("gradle-home")
    private val repo = File(System.getProperty("fixtureRepository"))
    private val root = Files.createTempDirectory(workspace.toPath(), "$fixture-$compiler-").toFile()
    val project: File = checkout("original")

    fun checkout(name: String): File = root.resolve(name).apply {
        source.resolve(fixture).copyRecursively(this)
        for (file in listOf("gradle.properties", "settings.gradle")) {
            source.resolve(file).copyTo(resolve(file))
            if (resolve("library").isDirectory) source.resolve(file).copyTo(resolve("library/$file"))
        }
    }

    private val ready = mutableSetOf<String>()

    // Keep retries outside the consumer. This project has no Reflekt repositories, plugins or tasks.
    private fun prepare(version: String) {
        if (version in ready) return
        val project = root.resolve("toolchain-$version")
        source.resolve("toolchain").copyRecursively(project)
        source.resolve("gradle.properties").copyTo(project.resolve("gradle.properties"))
        resolveKotlinPlugins(version, { attempt ->
            println("Kotlin $version plugin download failed on attempt $attempt")
            Thread.sleep(attempt * 2000L)
        }) { attempt ->
            val refresh = if (attempt > 1) arrayOf("--refresh-dependencies") else emptyArray()
            build("toolchain-$version-$attempt", project, "-Pcompiler=$version", "--info", *refresh, "help")
        }
        ready += version
    }

    fun run(label: String, vararg args: String, dir: File = project, version: String = compiler): BuildResult {
        check(repo.isDirectory) { "Run ./gradlew publishAllPublicationsToFixtureRepository first" }
        if ("--offline" !in args) {
            prepare(version)
            args.singleOrNull { it.startsWith("-PlibraryCompiler=") }?.let { prepare(it.substringAfter('=')) }
        }
        return build(label, dir, "-Pcompiler=$version", "-PreflektVersion=" + System.getProperty("reflektVersion"),
            "-PfixtureRepository=$repo", "-PfixtureCache=$root/cache", *args)
    }

    private fun build(label: String, dir: File, vararg args: String): BuildResult {
        val log = root.resolve("$label.log")
        println("TestKit log: $log")
        val env = System.getenv().toMutableMap().apply {
            remove("GRADLE_RO_DEP_CACHE")
            remove("GRADLE_OPTS")
            put("GRADLE_USER_HOME", home.absolutePath)
        }
        val runner = GradleRunner.create()
            .withGradleInstallation(File(System.getProperty("gradleInstallation")))
            .withTestKitDir(home)
            .withEnvironment(env)
            .withProjectDir(dir)
            .withArguments("--console=plain", "--stacktrace", *args)
        return log.bufferedWriter().use { runner.forwardStdOutput(it).forwardStdError(it).build() }
    }
}

internal fun BuildResult.expect(task: String, outcome: TaskOutcome) =
    assertEquals(outcome, task(task)?.outcome, "$task in $tasks")
