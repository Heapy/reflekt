package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileTree
import org.gradle.api.file.FileSystemOperations
import javax.inject.Inject
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.*
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption
import org.jetbrains.kotlin.compiler.plugin.devkit.DevKitSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

public enum class ReflectionMode { HYBRID, STRICT, REPORT }

public abstract class ReflektExtension {
    /** Exact qualified declarations or package prefixes ending in .*. Empty includes everything. */
    public abstract val indexIncludes: SetProperty<String>
    public abstract val closedWorldMain: Property<String>
    public abstract val mode: Property<ReflectionMode>
    public abstract val disabledOptimizations: SetProperty<Optimization>
    /** Add kotlin-reflect and its platform adapter to the application runtime. */
    public abstract val fallback: Property<Boolean>
    /** Add the Lite interfaces and adapter independently of the Full provider. */
    public abstract val lite: Property<Boolean>
    /** Enable discovery queries and named constructor helpers. */
    public abstract val dsl: Property<Boolean>
    public abstract val rewriteReflection: Property<Boolean>
}

public class ReflektPlugin : DevKitSupportPlugin(PluginInfo.PLUGIN_INFO) {
    override fun isApplicable(kotlinCompilation: KotlinCompilation<*>): Boolean =
        kotlinCompilation.platformType == KotlinPlatformType.jvm

    override fun Project.applyToCompilation(kotlinCompilation: KotlinCompilation<*>): Provider<List<SubpluginOption>> =
        extensions.getByType(ReflektExtension::class.java).run {
            rewriteReflection.zip(mode) { enabled, strategy ->
                listOf(
                    SubpluginOption("jvmIndex", "true"),
                    SubpluginOption("rewriteReflection", enabled.toString()),
                    SubpluginOption("mode", strategy.name),
                )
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
        target.registerConstructorAbi()
        val options = target.extensions.create("reflekt", ReflektExtension::class.java).apply {
            indexIncludes.convention(emptySet())
            disabledOptimizations.convention(emptySet())
            fallback.convention(false)
            lite.convention(false)
            dsl.convention(false)
            rewriteReflection.convention(true)
            mode.convention(ReflectionMode.HYBRID)
        }
        // The JVM index must see serialization's generated constructors and functions.
        target.pluginManager.withPlugin("org.jetbrains.kotlin.plugin.serialization") {
            target.tasks.withType(KotlinCompile::class.java).configureEach { task ->
                // A compilation can exclude a plugin even when it is applied to the project.
                task.compilerOptions.freeCompilerArgs.addAll(task.pluginClasspath.elements.map { files ->
                    if (files.any { it.asFile.name.startsWith("kotlin-serialization-compiler-plugin-") } &&
                        files.any { it.asFile.name.startsWith("${PluginInfo.PLUGIN_ARTIFACT.artifactId}-") })
                        listOf("-Xcompiler-plugin-order=org.jetbrains.kotlinx.serialization>${PluginInfo.PLUGIN_ID}")
                    else emptyList()
                })
            }
        }
        target.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            val sets = target.extensions.getByType(SourceSetContainer::class.java)
            target.bootstrap(options, sets.named("main").map { it.runtimeClasspath })
            sets.configureEach { source ->
                target.reflektDependencies(options, source.compileOnlyConfigurationName,
                    source.implementationConfigurationName, source.runtimeOnlyConfigurationName)
                val compilation = target.tasks.named(source.getCompileTaskName("kotlin"), KotlinCompile::class.java)
                val abi = target.constructorAbi(source.compileClasspathConfigurationName)
                compilation.configure { it.libraries.from(abi) }
                source.output.dir(target.indexTask(source.getTaskName("index", "Reflekt"), source.name, compilation))
            }
        }
        target.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            val kotlin = target.extensions.getByType(KotlinMultiplatformExtension::class.java)
            kotlin.targets.configureEach { platform ->
                if (platform.platformType != KotlinPlatformType.jvm) return@configureEach
                val main = platform.compilations.named(KotlinCompilation.MAIN_COMPILATION_NAME)
                target.bootstrap(options, main.map { listOf(it.output.allOutputs, it.runtimeDependencyFiles) })
                platform.compilations.configureEach { compilation ->
                    val source = compilation.defaultSourceSet
                    target.reflektDependencies(options, source.compileOnlyConfigurationName,
                        source.implementationConfigurationName, source.runtimeOnlyConfigurationName)
                    val name = "index" + source.name.replaceFirstChar { it.uppercase() } + "Reflekt"
                    val compile = target.tasks.named(compilation.compileKotlinTaskName, KotlinCompile::class.java)
                    val abi = target.constructorAbi(compilation.compileDependencyConfigurationName)
                    compile.configure { it.libraries.from(abi) }
                    compilation.output.classesDirs.from(target.indexTask(name, source.name, compile))
                }
            }
        }
    }
}

private fun Project.bootstrap(options: ReflektExtension, classpath: Provider<*>) {
    tasks.register("compileReflektBootstrap", GenerateBootstrap::class.java) {
        it.entryPoint.set(options.closedWorldMain)
        it.runtime.from(classpath)
        it.destination.set(layout.buildDirectory.dir("classes/reflekt/bootstrap"))
    }
}

private fun Project.indexTask(
    name: String, source: String, compilation: TaskProvider<KotlinCompile>,
) = tasks.register(name, IndexTask::class.java) { task ->
    task.dependsOn(compilation)
    task.classes.set(compilation.flatMap { it.destinationDirectory })
    task.output.set(layout.buildDirectory.dir("reflekt/$source"))
}

private fun Project.optionalDependency(
    configuration: String, enabled: Property<Boolean>, notation: String,
) {
    val dependency = dependencies.create(notation)
    configurations.named(configuration) { target ->
        target.dependencies.addAllLater(enabled.map { if (it) listOf(dependency) else emptyList() })
    }
}

private fun Project.reflektDependencies(
    options: ReflektExtension, compileOnly: String, implementation: String, runtime: String,
) {
    val compiler = PluginInfo.PLUGIN_ARTIFACT
    fun artifact(name: String) = "${compiler.groupId}:reflekt-$name:${compiler.version}"
    val full = "org.jetbrains.kotlin:kotlin-reflect:${getKotlinPluginVersion()}"
    dependencies.add(compileOnly, full)
    optionalDependency(implementation, options.lite, artifact("lite"))
    optionalDependency(runtime, options.lite, "org.jetbrains.kotlin:kotlin-metadata-jvm:${getKotlinPluginVersion()}")
    optionalDependency(implementation, options.dsl, artifact("dsl"))
    optionalDependency(runtime, options.fallback, full)
    optionalDependency(runtime, options.fallback, artifact("fallback"))
}

/** Package providers with their own source set. Never write into src or a Kotlin task's output. */
@CacheableTask
public abstract class IndexTask : DefaultTask() {
    @get:Inject public abstract val files: FileSystemOperations
    @get:Internal public abstract val classes: DirectoryProperty
    @get:OutputDirectory public abstract val output: DirectoryProperty

    @get:InputFiles
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public val providers: FileTree
        get() = classes.asFileTree.matching { it.include("**/ReflektIndex_????????????????????????.class") }

    @TaskAction public fun write() {
        val root = classes.get().asFile
        val pattern = Regex("ReflektIndex_[0-9a-f]{24}\\.class")
        val sources = providers.files.filter { it.name.matches(pattern) }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
        val staging = temporaryDir.resolve("linked")
        files.delete { it.delete(staging) }
        if (sources.isEmpty()) {
            files.delete { it.delete(output) }
            return
        }
        val names = linkDirectories(sources, staging)
        val file = staging.resolve(IndexFormat.SERVICE)
        file.parentFile.mkdirs()
        file.writeText(names.joinToString("\n", postfix = "\n"))
        files.sync { it.from(staging).into(output) }
    }
}
