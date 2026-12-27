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
        val size = jars.sumOf { it.length() }
        check(jars.files.size == 2) { "Expected both core and runtime, got ${jars.files}" }
        logger.lifecycle("Minimal Reflekt runtime $size bytes")
        check(size <= 200 * 1024) { "Minimal runtime $size bytes exceeds 200 KiB" }
    }
}
val verifyModulePath = tasks.register<Exec>("checkRuntimeModules") {
    group = "verification"
    description = "Reject split packages in the JVM application artifacts."
    inputs.files(runtimeModules).withNormalizer(ClasspathNormalizer::class.java)
    executable = File(System.getProperty("java.home"), "bin/java").absolutePath
    argumentProviders.add(CommandLineArgumentProvider {
        listOf("--module-path", runtimeModules.asPath, "--add-modules", "ALL-MODULE-PATH", "--validate-modules")
    })
}
verifyBoundaries.configure { dependsOn(verifyModulePath, verifyRuntimeSize) }

// The order is checked as well as the actual edges, so a change cannot introduce a package cycle.
val coreLayers = linkedMapOf(
    "model" to emptySet(), "contract" to emptySet(),
    "platform" to setOf("model"),
    "invocation" to setOf("model", "platform"),
    "metadata" to setOf("model", "invocation"),
    "access" to setOf("model", "invocation", "metadata"),
    "selection" to setOf("model", "invocation", "metadata", "access"),
    "index" to setOf("contract", "model", "invocation", "metadata", "selection", "platform"),
    "types" to setOf("index", "metadata"),
    "resolution" to setOf("model", "invocation", "metadata", "selection", "access", "index", "platform", "types"),
)
coreLayers.entries.forEachIndexed { index, (_, allowed) -> check(coreLayers.keys.take(index).containsAll(allowed)) }

subprojects {
    val module = name.removePrefix("reflekt-")
    pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        check(module == "compiler") { "Define production dependency rules for $name" }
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
        if (module != "gradle-plugin") runtimeModules.from(jar)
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
