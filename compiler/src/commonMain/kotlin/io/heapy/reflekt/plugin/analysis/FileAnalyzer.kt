package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.CLASS_NESTED_ANNOTATIONS
import io.heapy.reflekt.model.CLASS_SIGNATURE_ANNOTATIONS
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

internal data class FileIndex(
    val file: IrFile, val classes: List<IrClass>, val functions: List<IrSimpleFunction>,
    val properties: List<IrProperty>, val completeFacade: Boolean, val modifiers: Map<IrClass, Int>,
)

internal val IrFile.multifileFacade: Boolean
    get() = annotations.any { it.classSymbol.owner.fqNameWhenAvailable?.asString() == "kotlin.jvm.JvmMultifileClass" }

internal class AnnotationReaders {
    val values = mutableListOf<IrClass>()
    val nested = mutableListOf<IrClass>()
}

/** Snapshot the source declarations before lowering or adding synthetic providers. */
internal class FileAnalyzer(private val scope: IndexScope, private val facts: IncrementalFacts) {
    val annotationAccessors = AnnotationReaders()

    fun analyze(file: IrFile): FileIndex? {
        val classes = mutableListOf<IrClass>()
        collect(file, classes)
        val declared = file.declarations.filterIsInstance<IrSimpleFunction>()
        val functions = declared.filter(::indexFunction)
        val properties = file.declarations.filterIsInstance<IrProperty>().filter(::indexProperty)
        if (classes.isEmpty() && functions.isEmpty() && properties.isEmpty()) return null

        // A Lite file facade must never expose a partial list as its entire member set.
        val completeFacade = declared.size == functions.size && file.declarations.none { it is IrProperty } &&
            !file.multifileFacade

        return FileIndex(file, classes, functions, properties, completeFacade, classes.associateWith(scope::classModifiers))
    }

    private fun collect(container: IrDeclarationContainer, classes: MutableList<IrClass>, accessible: Boolean = true) {
        for (type in container.declarations.filterIsInstance<IrClass>()) {
            if (type.kind == ClassKind.ENUM_ENTRY) continue
            val visible = accessible && scope.visible(type)
            val indexed = visible && scope.included(type)
            val nested = !indexed && needsHeaderReader(type)
            if (nested) annotationAccessors.nested += type
            if (type.visibility == DescriptorVisibilities.PRIVATE) continue
            val accessor = type.hasPrivateDefault() || !indexed && type.needsAnnotationAccessor(scope.annotationAccess(type.file))
            facts.publish(type, indexed, accessor, nested, scope.parentRows)
            if (indexed) classes += type
            if (accessor) annotationAccessors.values += type
            collect(type, classes, visible)
        }
    }

    private fun needsHeaderReader(type: IrClass): Boolean {
        val access = scope.annotationAccess(type.file)
        val flags = access.classLookup(type)
        return flags and CLASS_NESTED_ANNOTATIONS != 0 ||
            flags and CLASS_SIGNATURE_ANNOTATIONS != 0 && access.signatureHeaders(type).any { it.forEnumeration }
    }

    private fun indexFunction(fn: IrSimpleFunction): Boolean =
        scope.included(fn) && fn.visibility == DescriptorVisibilities.PUBLIC && fn.typeParameters.none { it.isReified } &&
            fn.origin == IrDeclarationOrigin.DEFINED

    private fun indexProperty(property: IrProperty): Boolean {
        val getter = property.getter ?: return false
        return scope.included(property) && getter.visibility == DescriptorVisibilities.PUBLIC && !property.isDelegated &&
            getter.typeParameters.isEmpty() && getter.hasPropertyShape() &&
            (!property.isVar || property.setter?.visibility == DescriptorVisibilities.PUBLIC)
    }
}
