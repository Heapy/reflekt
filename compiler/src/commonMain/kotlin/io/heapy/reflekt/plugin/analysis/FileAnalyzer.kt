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
        val functions = file.declarations.filterIsInstance<IrSimpleFunction>().filter(::indexFunction)
        val properties = file.declarations.filterIsInstance<IrProperty>().filter(::indexProperty)
        if (classes.isEmpty() && functions.isEmpty() && properties.isEmpty()) return null

        // A Lite file facade must never expose a partial list as its entire member set.
        val completeFacade = file.declarations.none { it is IrProperty || it is IrSimpleFunction && it !in functions } &&
            file.annotations.none { it.classSymbol.owner.fqNameWhenAvailable?.asString() == "kotlin.jvm.JvmMultifileClass" }

        return FileIndex(file, classes, functions, properties, completeFacade)
    }

    private fun indexFunction(fn: IrSimpleFunction): Boolean =
        included(fn) && fn.visibility == DescriptorVisibilities.PUBLIC && fn.typeParameters.none { it.isReified } &&
            fn.origin == IrDeclarationOrigin.DEFINED && !fn.hasContextParameters()

    private fun indexProperty(property: IrProperty): Boolean {
        val getter = property.getter ?: return false
        return included(property) && getter.visibility == DescriptorVisibilities.PUBLIC && !property.isDelegated &&
            getter.typeParameters.isEmpty() && !getter.hasContextParameters() &&
            (!property.isVar || property.setter?.visibility == DescriptorVisibilities.PUBLIC)
    }
}
