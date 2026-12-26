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
