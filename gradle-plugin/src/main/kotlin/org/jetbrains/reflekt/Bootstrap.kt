package org.jetbrains.reflekt

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import java.util.zip.ZipFile
import javax.lang.model.SourceVersion

/** Link the providers of a final application, including dependency JARs, without loading user code. */
@CacheableTask
abstract class GenerateBootstrap : DefaultTask() {
    @get:Input abstract val entryPoint: Property<String>
    @get:Classpath abstract val runtime: ConfigurableFileCollection
    @get:OutputDirectory abstract val destination: DirectoryProperty

    @TaskAction fun generate() {
        val service = "META-INF/services/org.jetbrains.reflekt.ReflektIndex"
        val providers = linkedSetOf<String>()
        val entry = entryPoint.get()
        require(SourceVersion.isName(entry)) { "Invalid Reflekt entry point: $entry" }
        for (root in runtime.files) {
            val lines = when {
                root.isDirectory -> root.resolve(service).takeIf { it.isFile }?.readLines()
                root.isFile && root.extension == "jar" -> ZipFile(root).use { zip ->
                    zip.getEntry(service)?.let { zip.getInputStream(it).bufferedReader().use { reader -> reader.readLines() } }
                }
                else -> null
            }
            lines.orEmpty().map { it.substringBefore('#').trim() }.filter(String::isNotEmpty).forEach {
                require(SourceVersion.isName(it)) { "Invalid Reflekt provider name in $root" }
                providers += it
            }
        }
        val file = destination.file("ReflektBootstrap.java").get().asFile
        file.parentFile.mkdirs()
        file.writeText(buildString {
            appendLine("public final class ReflektBootstrap {")
            appendLine("  public static void main(String[] args) throws Exception {")
            appendLine("    org.jetbrains.reflekt.IndexKt.installReflektIndex(")
            appendLine(providers.joinToString(",\n") { "      new $it()" })
            appendLine("    );")
            appendLine("    $entry.main(args);")
            appendLine("  }")
            appendLine("}")
        })
    }
}
