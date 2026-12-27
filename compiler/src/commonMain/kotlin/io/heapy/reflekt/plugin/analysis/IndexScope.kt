package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.ClassOperation
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.outputDirectory
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

internal enum class IndexOrigin { FILE, MODULE, UNINDEXED, DEPENDENCY }

/** Kotlin IC resolves unchanged declarations from the current compilation's output directory. */
internal class IndexScope(private val includes: Set<String>, configuration: CompilerConfiguration) {
    private val output = configuration.outputDirectory?.absoluteFile?.normalize()?.invariantSeparatorsPath?.plus("/")
    private val prefixes = includes.filter { it.endsWith(".*") }.map { it.dropLast(1) }

    fun included(declaration: IrDeclarationWithName): Boolean {
        if (includes.isEmpty()) return true
        val name = declaration.fqNameWhenAvailable?.asString() ?: return false
        return name in includes || prefixes.any(name::startsWith)
    }

    fun origin(type: IrClass, file: IrFile, query: ClassOperation?): IndexOrigin = when {
        !local(type) -> IndexOrigin.DEPENDENCY
        !included(type) || !generateSequence(type) { it.parent as? IrClass }.all(::visible) -> IndexOrigin.UNINDEXED
        // The owner stores the companion's type. Only the companion's own entry supplies the instance.
        query == ClassOperation.COMPANION_OBJECT_INSTANCE && type.companionDeclaration()?.let(::included) == false ->
            IndexOrigin.UNINDEXED
        type.fileOrNull === file -> IndexOrigin.FILE
        else -> IndexOrigin.MODULE
    }

    private fun local(type: IrClass): Boolean {
        if (type.fileOrNull != null) return true
        val source = type.source as? KotlinJvmBinarySourceElement ?: return false
        return output != null && source.binaryClass.location.startsWith(output)
    }

    fun visible(type: IrClass): Boolean = type.visibility == DescriptorVisibilities.PUBLIC && type.kind != ClassKind.ENUM_ENTRY
}
