package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.ClassOperation
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*

internal fun IrType.extensionMarker(): IrClass? = annotations.firstOrNull {
    it.classSymbol.owner.fqNameWhenAvailable?.asString() == "kotlin.ExtensionFunctionType"
}?.classSymbol?.owner

internal fun IrType.hasExtensionType(): Boolean =
    extensionMarker() != null || (this as? IrSimpleType)?.arguments?.any { it.typeOrNull?.hasExtensionType() == true } == true

// Read-only and mutable declarations share one JVM class. Its KClass exposes the read-only hierarchy.
internal fun IrBuiltIns.readOnlyClass(type: IrClassSymbol?): IrClassSymbol? = when (type) {
    mutableIterableClass -> iterableClass
    mutableCollectionClass -> collectionClass
    mutableListClass -> listClass
    mutableSetClass -> setClass
    mutableMapClass -> mapClass
    mutableMapEntryClass -> mapEntryClass
    mutableIteratorClass -> iteratorClass
    mutableListIteratorClass -> listIteratorClass
    else -> null
}

// Full appends Any when Kotlin metadata declares only interfaces. Lite keeps the declared list.
internal fun IrClass.hasImplicitAny() = superTypes.none { it.classOrNull?.owner?.kind == ClassKind.CLASS }

internal class TypeAnalyzer(private val plugin: IrPluginContext) {
    // Retain the declared KType on the incoming edge. Only the next lookup goes through KClass.
    private fun IrClass.classView() = plugin.irBuiltIns.readOnlyClass(symbol)?.owner ?: this

    // K2 places the implicit Object before a Java declaration's interfaces. Full visits it last.
    private fun IrClass.parents(): List<IrType> {
        val edges = superTypes
        return if (edges.size > 1 && edges.first().isAny() && isFromJava()) edges.drop(1) + edges.first() else edges
    }

    fun supertypes(owner: IrClass, operation: ClassOperation): Set<IrType>? {
        val types = linkedSetOf<IrType>()
        fun visit(type: IrClass, arguments: List<IrType>): Boolean {
            val parents = type.parents().map { it.substitute(type.typeParameters, arguments) }
            for (superType in parents) {
                val parentClass = superType.classOrNull?.owner ?: return false
                if (parentClass.visibility != PUBLIC || parentClass.isInner) return false
                if (types.add(superType) && operation == ClassOperation.ALL_SUPERTYPES) {
                    val args = (superType as IrSimpleType).arguments.map { it.typeOrNull ?: return false }
                    if (!visit(parentClass.classView(), args)) return false
                }
            }
            if (type.symbol != plugin.irBuiltIns.anyClass && type.hasImplicitAny()) {
                types += plugin.irBuiltIns.anyType
            }
            return true
        }
        if (!visit(owner, owner.typeParameters.map { it.defaultType })) return null
        return types
    }

    fun relatedClasses(owner: IrClass, operation: ClassOperation): Collection<IrClass>? {
        val types = when (operation) {
            ClassOperation.NESTED_CLASSES ->
                owner.declarations.filterIsInstance<IrClass>().filter { it.kind != ClassKind.ENUM_ENTRY }
            ClassOperation.SEALED_SUBCLASSES ->
                if (owner.modality == Modality.SEALED) owner.sealedSubclasses.map { it.owner } else emptyList()
            ClassOperation.SUPERCLASSES, ClassOperation.ALL_SUPERCLASSES -> superclasses(owner, operation)
            else -> error("Unexpected class query $operation")
        }
        return types.takeIf { it.all { type -> type.visibility == PUBLIC } }
    }

    private fun superclasses(owner: IrClass, operation: ClassOperation): Set<IrClass> {
        val classes = linkedSetOf<IrClass>()
        fun visit(type: IrClass) {
            val parents = type.parents().mapNotNull { it.classOrNull?.owner }
            for (superclass in parents) {
                if (classes.add(superclass) && operation == ClassOperation.ALL_SUPERCLASSES) visit(superclass.classView())
            }
            // KClass includes Any as the implicit class parent when IR lists interfaces alone.
            if (type.symbol != plugin.irBuiltIns.anyClass && type.hasImplicitAny()) {
                classes += plugin.irBuiltIns.anyClass.owner
            }
        }
        visit(owner)
        return classes
    }
}
