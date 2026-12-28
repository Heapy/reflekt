import java.io.File
import javax.tools.ToolProvider
import org.jetbrains.kotlin.build.report.BuildReporter
import org.jetbrains.kotlin.build.report.ICReporter
import org.jetbrains.kotlin.build.report.ICReporterBase
import org.jetbrains.kotlin.build.report.metrics.DoNothingBuildMetricsReporter
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.common.messages.MessageRenderer
import org.jetbrains.kotlin.cli.common.messages.PrintingMessageCollector
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.incremental.ChangedFiles
import org.jetbrains.kotlin.incremental.ClasspathChanges
import org.jetbrains.kotlin.incremental.ClasspathSnapshotFiles
import org.jetbrains.kotlin.incremental.ConfigurationInputs
import org.jetbrains.kotlin.incremental.IncrementalCompilationFeatures
import org.jetbrains.kotlin.incremental.IncrementalJvmCompilerRunner
import org.jetbrains.kotlin.incremental.storage.FileLocations

private object HistoryReporter : ICReporterBase() {
    override fun report(message: () -> String, severity: ICReporter.ReportSeverity) {
        println("IC-MSG: ${message()}")
    }

    override fun reportCompileIteration(incremental: Boolean, sourceFiles: Collection<File>, exitCode: ExitCode) {
        println("IC-STEP: $incremental ${sourceFiles.map { it.name }.sorted()} $exitCode")
    }
}

// Build against each tested K2. Run each phase in a new JVM so only the on-disk IC state crosses rounds.
fun main(cli: Array<String>) {
    val root = File(cli[0]).absoluteFile
    val edit = cli[1] == "HistoryEdit"
    val src = File(root, "src")
    val build = File(root, if (cli[1] == "HistoryClean") "clean" else "build")
    val output = File(build, "classes")
    val cache = File(build, "cache")
    val compiler = K2JVMCompiler()
    val args = compiler.createArguments()
    compiler.parseArguments(cli.drop(2).toTypedArray(), args)
    args.incrementalCompilation = true
    args.destination = output.path
    args.javaSourceRoots = arrayOf(src.path)
    val collector = PrintingMessageCollector(System.err, MessageRenderer.PLAIN_FULL_PATHS, true)
    // All binaries, compiler switches and the plugin stay pinned across the single source edit.
    val runner = IncrementalJvmCompilerRunner(
        cache, BuildReporter(HistoryReporter, DoNothingBuildMetricsReporter), listOf(output, cache),
        ClasspathChanges.ClasspathSnapshotEnabled.IncrementalRun.NoChanges(ClasspathSnapshotFiles(emptyList(), cache)),
        setOf("kt", "kts"), IncrementalCompilationFeatures()
    )
    val files = src.walkTopDown().filter { it.isFile }.toList().sorted()
    val changes = if (edit) ChangedFiles.DeterminableFiles.Known(listOf(File(src, "Ancestor.kt")), emptyList())
        else ChangedFiles.Unknown
    val result = runner.compile(
        files, args, collector, changes, FileLocations(root, build), ConfigurationInputs(emptyMap(), emptyList())
    )
    check(result == ExitCode.OK) { result }
    if (!edit) {
        val javac = ToolProvider.getSystemJavaCompiler()
        check(javac.run(null, null, null, "-cp", output.path, "-d", output.path, File(src, "sample/Bridge.java").path) == 0)
    }
}
