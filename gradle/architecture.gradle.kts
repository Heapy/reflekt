import java.io.PrintWriter
import java.io.StringWriter
import java.util.spi.ToolProvider
import java.util.zip.ZipFile
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier

// Direct production edges. A test fixture can depend on any adapter.
val moduleEdges = mapOf(
    "core" to emptySet(),
    "runtime" to setOf("core"),
    "dsl" to setOf("runtime"),
    "lite" to setOf("runtime"),
    "fallback" to setOf("core"),
    "gradle-plugin" to emptySet(),
)
val stdlib = setOf("org.jetbrains.kotlin:kotlin-stdlib", "org.jetbrains:annotations")
val liteDependencies = setOf(
    "org.jetbrains.kotlinx:kotlinx.reflect.lite", "org.jetbrains.kotlin:kotlin-metadata-jvm",
    "com.google.protobuf:protobuf-java",
)

val verifyBoundaries = tasks.register("checkArchitecture") {
    group = "verification"
    description = "Check JVM library dependencies and references in published bytecode."
}
tasks.named("check") { dependsOn(verifyBoundaries) }

val runtimeModules = objects.fileCollection()
val minimalRuntime = objects.fileCollection()
val verifyRuntimeSize = tasks.register("checkMinimalRuntime") {
    group = "verification"
    description = "Measure the shipped core and standard adapter JARs."
    val jars = minimalRuntime
    inputs.files(jars)
    doLast {
        check(jars.files.size == 2 && jars.all { it.isFile && it.length() > 0 }) {
            "Expected both core and runtime JARs, got ${jars.files}"
        }
        val size = jars.sumOf { it.length() }
        logger.lifecycle("Minimal Reflekt runtime $size bytes")
        val target = 200 * 1024
        if (size > target) logger.warn("Minimal runtime exceeds the advisory 200 KiB target by ${size - target} bytes")
    }
}
val verifyModulePath = tasks.register<Exec>("checkRuntimeModules") {
    group = "verification"
    description = "Reject split packages in the JVM application artifacts."
    val modules = runtimeModules
    inputs.files(modules).withNormalizer(ClasspathNormalizer::class.java)
    executable = File(System.getProperty("java.home"), "bin/java").absolutePath
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("--module-path", modules.asPath, "--add-modules", "ALL-MODULE-PATH", "--validate-modules")
    })
}
verifyBoundaries.configure { dependsOn(verifyModulePath, verifyRuntimeSize) }

// Keep ASM on a separate tooling classpath. Neither the plugin nor a published application ships it.
val architectureTools = configurations.create("architectureTools") { isCanBeConsumed = false }
dependencies.add(architectureTools.name, "org.ow2.asm:asm-commons:9.9.1")
dependencies.add(architectureTools.name, "org.ow2.asm:asm-analysis:9.9.1")
val compileRules = tasks.register<JavaCompile>("compileArchitectureRules") {
    source("gradle/architecture")
    classpath = architectureTools
    destinationDirectory.set(layout.buildDirectory.dir("architecture/classes"))
    sourceCompatibility = "17"
    targetCompatibility = "17"
    options.release.set(17)
}
val devKitTargets = objects.fileCollection()
val pluginArtifact = objects.fileCollection()
val decisions = layout.projectDirectory.file("gradle/generated-index-abi.tsv")
val reports = layout.buildDirectory.dir("reports/architecture")
val checkBytecode = tasks.register<JavaExec>("checkArchitectureBytecode") {
    group = "verification"
    classpath(compileRules, architectureTools)
    mainClass.set("architecture.Architecture")
    val plugin = pluginArtifact
    val targets = files(runtimeModules, devKitTargets)
    inputs.files(plugin, targets).withNormalizer(ClasspathNormalizer::class.java)
    inputs.file(decisions)
    outputs.dir(reports)
    args(decisions.asFile, reports.get().asFile)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(plugin.singleFile.absolutePath) + targets.files.map { it.absolutePath }
    })
}
val checkControls = tasks.register<Exec>("checkOptimizationControls") {
    group = "verification"
    dependsOn(checkBytecode)
    commandLine("python3", "integration/architecture_controls.py", reports.get().file("optimizations.txt").asFile)
}
verifyBoundaries.configure { dependsOn(checkControls) }

// The order is checked as well as the actual edges, so a change cannot introduce a package cycle.
val coreLayers = linkedMapOf(
    "model" to emptySet(), "contract" to emptySet(),
    "platform" to setOf("model"),
    "invocation" to setOf("model", "platform"),
    "metadata" to setOf("model", "invocation"),
    "types.graph" to setOf("metadata"),
    "metadata.linking" to setOf("model", "invocation", "metadata", "types.graph"),
    "access" to setOf("model", "invocation", "metadata"),
    "selection" to setOf("model", "invocation", "metadata", "access"),
    "index" to setOf("contract", "model", "invocation", "metadata", "metadata.linking", "selection", "platform"),
    "types" to setOf("index", "metadata", "types.graph"),
    "resolution" to setOf("model", "invocation", "metadata", "selection", "access", "index", "platform", "types"),
)
coreLayers.entries.forEachIndexed { index, (_, allowed) -> check(coreLayers.keys.take(index).containsAll(allowed)) }

subprojects {
    val module = name.removePrefix("reflekt-")
    pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        check(module == "compiler") { "Define production dependency rules for $name" }
        val targets = tasks.matching { it.name.matches(Regex("compileKotlinK[0-9]+")) }
        devKitTargets.builtBy(targets)
        devKitTargets.from(providers.provider {
            targets.map { task ->
                val target = task.name.removePrefix("compileKotlin").lowercase()
                layout.buildDirectory.dir("classes/kotlin/$target/main").get()
            }
        })
        // DevKit's defaultTestDataLibraries carries the DSL into box tests only.
        val compilerPaths = providers.provider {
            configurations.filter { it.name.matches(Regex("k[0-9]+(Main|EntryPoint)?(Compile|Runtime)Classpath")) }
                .associate { classpath ->
                    classpath.name to classpath.allDependencies.filter {
                        it is ProjectDependency || it.group == project.group.toString()
                    }.map { it.name }
                }
        }
        val checks = tasks.register("checkModuleBoundaries") {
            group = "verification"
            inputs.property("compilerPaths", compilerPaths)
            doLast {
                val paths = compilerPaths.get()
                check(paths.isNotEmpty()) { "No DevKit compilation classpaths" }
                val violations = paths.filterValues { it.isNotEmpty() }
                check(violations.isEmpty()) { "The compiler must only share sources with Reflekt modules: $violations" }
            }
        }
        verifyBoundaries.configure { dependsOn(checks) }
    }
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        val expected = moduleEdges.getValue(module).map { ":reflekt-$it" }.toSet()
        val compile = configurations.getByName("compileClasspath")
        val runtime = configurations.getByName("runtimeClasspath")
        val direct = providers.provider {
            listOf(compile, runtime).flatMap { classpath ->
                classpath.allDependencies.withType<ProjectDependency>().map { it.path }
            }.toSet()
        }
        val allowed = if (module == "lite") stdlib + liteDependencies else stdlib
        val jar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
        if (module == "gradle-plugin") pluginArtifact.from(jar) else runtimeModules.from(jar)
        if (module in setOf("core", "runtime")) minimalRuntime.from(jar)
        if (module == "core") {
            val layers = coreLayers
            val dependencies = tasks.register("checkCorePackages") {
                group = "verification"
                inputs.file(jar)
                inputs.property("permittedEdges", layers)
                doLast {
                    val report = StringWriter()
                    val tool = ToolProvider.findFirst("jdeps").orElseThrow { GradleException("Run Gradle on a full JDK") }
                    val result = tool.run(PrintWriter(report), PrintWriter(report), "--multi-release", "17",
                        "-verbose:package", "-filter:package", jar.get().asFile.absolutePath)
                    check(result == 0) { report.toString() }
                    val root = "io.heapy.reflekt."
                    val packages = mutableSetOf<String>()
                    for (line in report.toString().lineSequence()) {
                        val parts = line.trim().split(Regex("\\s+"), limit = 4)
                        if (parts.size < 3 || parts[1] != "->" || !parts[0].startsWith(root)) continue
                        val source = parts[0].removePrefix(root)
                        packages.add(source)
                        if (!parts[2].startsWith(root)) continue
                        val target = parts[2].removePrefix(root)
                        check(target in layers.getValue(source)) { "Forbidden core dependency $source -> $target" }
                    }
                    check(packages == layers.keys) { "Unexpected core packages $packages, expected ${layers.keys}" }
                }
            }
            verifyBoundaries.configure { dependsOn(dependencies) }
        }
        val checks = tasks.register("checkModuleBoundaries") {
            group = "verification"
            inputs.file(jar)
            inputs.property("edges", direct)
            if (module != "gradle-plugin") {
                for (classpath in listOf(compile, runtime)) {
                    val libraries = classpath.incoming.artifacts.resolvedArtifacts.map { artifacts ->
                        artifacts.mapNotNull { artifact ->
                            when (val id = artifact.id.componentIdentifier) {
                                is ModuleComponentIdentifier -> "${id.group}:${id.module}"
                                is ProjectComponentIdentifier -> null
                                else -> id.displayName
                            }
                        }.toSet()
                    }
                    val permitted = if (module == "fallback" && classpath == compile)
                        allowed + "org.jetbrains.kotlin:kotlin-reflect" else allowed
                    val label = "$module ${classpath.name}"
                    inputs.property(classpath.name, libraries)
                    doLast {
                        val unexpected = libraries.get() - permitted
                        check(unexpected.isEmpty()) { "$label has forbidden libraries $unexpected" }
                    }
                }
            }
            val forbidden = buildList {
                if (module == "gradle-plugin") {
                    for (pkg in listOf("ir", "fir", "backend", "descriptors", "cli", "config", "resolve")) {
                        add("org/jetbrains/kotlin/$pkg/")
                    }
                } else {
                    add("org/jetbrains/kotlin/")
                    add("com/intellij/")
                }
                if (module != "lite") add("kotlinx/reflect/lite/")
                if (module != "fallback") {
                    add("kotlin/reflect/full/")
                    add("kotlin/reflect/jvm/")
                }
            }
            doLast {
                check(direct.get() == expected) { "$module must depend on $expected, found ${direct.get()}" }
                ZipFile(jar.get().asFile).use { archive ->
                    for (entry in archive.entries()) {
                        if (!entry.name.endsWith(".class")) continue
                        // JVM descriptors, signatures, Kotlin metadata and binary names used by Class.forName.
                        val body = archive.getInputStream(entry).use { it.readBytes().toString(Charsets.ISO_8859_1) }
                        for (prefix in forbidden) {
                            check(prefix !in body && prefix.replace('/', '.') !in body) {
                                "$module ${entry.name} references forbidden package $prefix"
                            }
                        }
                    }
                }
            }
        }
        verifyBoundaries.configure { dependsOn(checks) }
    }
}

val generatedCompiler = providers.gradleProperty("linkCompiler")
tasks.register<JavaExec>("checkGeneratedLinks") {
    group = "verification"
    description = "Check JVM links in compiled operation fixtures against the index ABI manifest."
    classpath(compileRules, architectureTools)
    mainClass.set("architecture.GeneratedLinks")
    val report = reports.get().file("generated-index-abi.txt")
    val base = layout.buildDirectory.dir(generatedCompiler.map { "operations-$it" })
    val optimizations = reports.get().file("optimizations.txt")
    val sites = base.map { it.dir("generated-links") }
    inputs.files(report, optimizations)
    inputs.dir(sites)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(report.asFile.absolutePath, optimizations.asFile.absolutePath, sites.get().asFile.absolutePath)
    })
}
