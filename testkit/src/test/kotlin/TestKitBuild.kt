package testkit

import java.io.File
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner

/** Only the standalone plugin requests can be retried. Actual build tasks always run once. */
internal fun preparePlugins(home: File, project: File, compiler: String? = null) {
    val version = if (compiler == null) emptyArray() else arrayOf("-Pcompiler=$compiler")
    resolveKotlinPlugins(compiler, { attempt ->
        val seconds = 20 * attempt
        println("Retrying ${project.name} plugin downloads in $seconds seconds")
        Thread.sleep(seconds * 1_000L)
    }) { attempt ->
        val log = project.resolveSibling("${project.name}-$attempt.log")
        val result = runInTestKit(home, project, log, *version, "--info", "--no-build-cache", "--no-configuration-cache", "help")
        check(result.tasks.map { it.path } == listOf(":help")) { "Unexpected toolchain tasks: ${result.tasks}" }
    }
}

internal fun runInTestKit(home: File, project: File, log: File, vararg args: String): BuildResult {
    println("TestKit log: $log")
    // The isolated TestKit home does not inherit the runner's init.d scripts.
    val mirror = System.getenv("REFLEKT_CENTRAL_MIRROR")?.let {
        val source = File(System.getProperty("producerSources"))
        listOf("--init-script", source.resolve(".github/actions/setup-gradle/central.init.gradle").path)
    }.orEmpty()
    val runner = GradleRunner.create()
        .withGradleInstallation(File(System.getProperty("gradleInstallation")))
        .withTestKitDir(home)
        .withEnvironment(isolatedEnvironment(home.absolutePath, System.getenv()))
        .withProjectDir(project)
        .withArguments(listOf("--console=plain", "--stacktrace", "--max-workers=2") + mirror + args)
    return log.bufferedWriter().use { runner.forwardStdOutput(it).forwardStdError(it).build() }
}
