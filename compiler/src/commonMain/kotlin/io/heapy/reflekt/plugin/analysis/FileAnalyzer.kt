package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

internal data class FileIndex(
    val file: IrFile, val classes: List<IrClass>, val functions: List<IrSimpleFunction>,
    val properties: List<IrProperty>, val completeFacade: Boolean,
)

/** Snapshot the source declarations before lowering or adding synthetic providers. */
internal class FileAnalyzer(private val includes: Set<String>) {
    private val prefixes = includes.filter { it.endsWith(".*") }.map { it.dropLast(1) }

    private fun included(declaration: IrDeclarationWithName): Boolean {
        if (includes.isEmpty()) return true
        val name = declaration.fqNameWhenAvailable?.asString() ?: return false
        return name in includes || prefixes.any(name::startsWith)
    }

    fun analyze(file: IrFile): FileIndex? {
        val classes = mutableListOf<IrClass>()
        fun collect(container: IrDeclarationContainer) {
            for (type in container.declarations.filterIsInstance<IrClass>()) {
                if (type.visibility != DescriptorVisibilities.PUBLIC || type.kind == ClassKind.ENUM_ENTRY) continue
                if (included(type)) classes += type
                collect(type)
            }
        }
        collect(file)
        val functions = file.declarations.filterIsInstance<IrSimpleFunction>().filter {
            included(it) && it.visibility == DescriptorVisibilities.PUBLIC && it.typeParameters.none { p -> p.isReified } &&
                it.origin == IrDeclarationOrigin.DEFINED && it.parameters.none { p -> p.kind == IrParameterKind.Context }
        }
        val properties = file.declarations.filterIsInstance<IrProperty>().filter { prop ->
            val getter = prop.getter
            included(prop) && getter != null && getter.visibility == DescriptorVisibilities.PUBLIC && !prop.isDelegated &&
                getter.typeParameters.isEmpty() && getter.parameters.none { it.kind == IrParameterKind.Context } &&
                (!prop.isVar || prop.setter?.visibility == DescriptorVisibilities.PUBLIC)
        }
        if (classes.isEmpty() && functions.isEmpty() && properties.isEmpty()) return null

        // A Lite file facade must never expose a partial list as its entire member set.
        val completeFacade = file.declarations.none { it is IrProperty || it is IrSimpleFunction && it !in functions } &&
            file.annotations.none { it.classSymbol.owner.fqNameWhenAvailable?.asString() == "kotlin.jvm.JvmMultifileClass" }

        return FileIndex(file, classes, functions, properties, completeFacade)
    }
}
