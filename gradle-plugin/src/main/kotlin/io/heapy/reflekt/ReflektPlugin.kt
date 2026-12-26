package io.heapy.reflekt

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileTree
import org.gradle.api.file.FileSystemOperations
import javax.inject.Inject
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.*
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption
import org.jetbrains.kotlin.compiler.plugin.devkit.DevKitSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

enum class ReflectionMode { HYBRID, STRICT, REPORT }

abstract class ReflektExtension {
    /** Exact qualified declarations or package prefixes ending in .*. Empty includes everything. */
    abstract val indexIncludes: SetProperty<String>
    abstract val closedWorldMain: Property<String>
    abstract val mode: Property<ReflectionMode>
    abstract val disabledOptimizations: SetProperty<Optimization>
    /** Add kotlin-reflect and its platform adapter to the application runtime. */
    abstract val fallback: Property<Boolean>
    /** Add the Lite interfaces and adapter independently of the Full provider. */
    abstract val lite: Property<Boolean>
    abstract val rewriteReflection: Property<Boolean>
}

class ReflektPlugin : DevKitSupportPlugin(PluginInfo.PLUGIN_INFO) {
    override fun isApplicable(kotlinCompilation: KotlinCompilation<*>) =
        kotlinCompilation.platformType == KotlinPlatformType.jvm &&
            kotlinCompilation.target.project.pluginManager.hasPlugin("org.jetbrains.kotlin.jvm")

    override fun Project.applyToCompilation(kotlinCompilation: KotlinCompilation<*>) =
        extensions.getByType(ReflektExtension::class.java).run {
            rewriteReflection.zip(mode) { enabled, strategy ->
                listOf(SubpluginOption("rewriteReflection", enabled.toString()), SubpluginOption("mode", strategy.name))
            }.zip(disabledOptimizations) { options, disabled ->
                if (disabled.isEmpty()) options else options + SubpluginOption(
                    "disabledOptimizations", disabled.map { it.name }.sorted().joinToString("|"),
                )
            }.zip(indexIncludes) { options, includes ->
                if (includes.isEmpty()) options else {
                    require(includes.none { it.isBlank() || '|' in it || '*' in it.removeSuffix(".*") })
                    options + SubpluginOption("indexIncludes", includes.sorted().joinToString("|"))
                }
            }
        }

    override fun apply(target: Project) {
        val options = target.extensions.create("reflekt", ReflektExtension::class.java).apply {
            indexIncludes.convention(emptySet())
            disabledOptimizations.convention(emptySet())
            fallback.convention(false)
            lite.convention(false)
            rewriteReflection.convention(true)
            mode.convention(ReflectionMode.HYBRID)
        }
        target.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            target.reflektDependencies(options)
            val sets = target.extensions.getByType(SourceSetContainer::class.java)
            val entry = target.extensions.getByType(ReflektExtension::class.java).closedWorldMain
            val main = sets.named("main")
            val generate = target.tasks.register("generateReflektBootstrap", GenerateBootstrap::class.java) {
                it.entryPoint.set(entry)
                it.runtime.from(main.map { source -> source.runtimeClasspath })
                it.destination.set(target.layout.buildDirectory.dir("generated/reflekt/bootstrap"))
            }
            target.tasks.register("compileReflektBootstrap", JavaCompile::class.java) {
                it.source(generate.flatMap { task -> task.destination })
                it.classpath = main.get().runtimeClasspath
                it.options.release.set(17)
                it.destinationDirectory.set(target.layout.buildDirectory.dir("classes/reflekt/bootstrap"))
            }
            sets.configureEach { source ->
                val compilation = target.tasks.named(source.getCompileTaskName("kotlin"), KotlinCompile::class.java)
                val index = target.tasks.register(source.getTaskName("index", "Reflekt"), IndexTask::class.java) {
                    it.dependsOn(compilation)
                    it.classes.set(compilation.flatMap { task -> task.destinationDirectory })
                    it.output.set(target.layout.buildDirectory.dir("reflekt/${source.name}"))
                }
                source.output.dir(index)
            }
        }
    }
}

private fun Project.optionalDependency(
    configuration: String, enabled: Property<Boolean>, notation: String,
) {
    val dependency = dependencies.create(notation)
    configurations.named(configuration) { target ->
        target.dependencies.addAllLater(enabled.map { if (it) listOf(dependency) else emptyList() })
    }
}

private fun Project.reflektDependencies(options: ReflektExtension) {
    val compiler = PluginInfo.PLUGIN_ARTIFACT
    fun artifact(name: String) = "${compiler.groupId}:reflekt-$name:${compiler.version}"
    val full = "org.jetbrains.kotlin:kotlin-reflect:${getKotlinPluginVersion()}"
    dependencies.add("compileOnly", full)
    optionalDependency("implementation", options.lite, artifact("lite"))
    optionalDependency("runtimeOnly", options.fallback, full)
    optionalDependency("runtimeOnly", options.fallback, artifact("fallback"))
}

/** Package providers with their own source set. Never write into src or a Kotlin task's output. */
@CacheableTask
abstract class IndexTask : DefaultTask() {
    @get:Inject abstract val files: FileSystemOperations
    @get:Internal abstract val classes: DirectoryProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @get:InputFiles
    @get:SkipWhenEmpty
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val providers: FileTree
        get() = classes.asFileTree.matching { it.include("**/ReflektIndex_????????????????????????.class") }

    @TaskAction fun write() {
        val root = classes.get().asFile
        val pattern = Regex("ReflektIndex_[0-9a-f]{24}\\.class")
        val sources = providers.files.filter { it.name.matches(pattern) }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
        val staging = temporaryDir.resolve("linked")
        files.delete { it.delete(staging) }
        val names = linkDirectories(sources, staging)
        val file = staging.resolve("META-INF/services/io.heapy.reflekt.ReflektIndex")
        file.parentFile.mkdirs()
        file.writeText(names.joinToString("\n", postfix = "\n"))
        files.sync { it.from(staging).into(output) }
    }
}
