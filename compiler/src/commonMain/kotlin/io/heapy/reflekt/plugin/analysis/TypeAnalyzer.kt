package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.ClassOperation
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.fir.lazy.Fir2IrLazyClass
import org.jetbrains.kotlin.fir.types.CompilerConeAttributes
import org.jetbrains.kotlin.fir.types.FirResolvedTypeRef
import org.jetbrains.kotlin.fir.types.classId
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.expressions.IrAnnotation
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.types.Variance

internal fun IrClass.nestedTypes(): List<IrClass> =
    declarations.filterIsInstance<IrClass>().filter { it.kind != ClassKind.ENUM_ENTRY }

internal fun IrType.extensionMarker(): IrClass? = annotations.firstOrNull {
    it.classSymbol.owner.fqNameWhenAvailable?.asString() == "kotlin.ExtensionFunctionType"
}?.classSymbol?.owner

internal fun IrSimpleType.redundantProjection(index: Int): Boolean {
    val argument = arguments[index] as? IrTypeProjection ?: return false
    if (argument.variance == Variance.INVARIANT) return false
    val owner = classifier.owner as? IrClass ?: return false
    return owner.typeParameters.getOrNull(index)?.variance == argument.variance
}

internal fun IrType.hasTypeMarkers(): Boolean {
    if (extensionMarker() != null) return true
    val type = this as? IrSimpleType ?: return false
    return type.arguments.indices.any { type.redundantProjection(it) || type.arguments[it].typeOrNull?.hasTypeMarkers() == true }
}

// K2 presents a Java array as Array<out E> for type checking. Reflection reads
// the invariant component. A Kotlin Array<out E> used as E has no such marker.
internal fun IrType.hasFlexibleArrayElements(): Boolean =
    annotations.any { it.classSymbol.owner.classId == StandardClassIds.Annotations.FlexibleArrayElementVariance }

internal fun IrType.containsFlexibleArray(): Boolean = hasFlexibleArrayElements() ||
    (this as? IrSimpleType)?.arguments?.any { it.typeOrNull?.containsFlexibleArray() == true } == true

internal fun IrType.isRawJavaType(): Boolean =
    annotations.any { it.classSymbol.owner.classId == StandardClassIds.Annotations.RawTypeAnnotation }

internal expect val legacyRawBounds: Boolean

// K2 lowers both Parent and Parent<Object> to Parent<Any!>. Only the former
// erases method variables. The Java declaration retains the marker in FIR.
internal fun List<IrSimpleType>.hasRawJavaParent(): Boolean {
    for (i in 1 until size) {
        val child = this[i - 1].classOrNull?.owner as? Fir2IrLazyClass ?: continue
        if (!child.isFromJava()) continue
        val parent = this[i].classOrNull?.owner?.classId ?: continue
        for (reference in child.fir.superTypeRefs) {
            val type = (reference as? FirResolvedTypeRef)?.coneType ?: continue
            if (type.classId == parent && CompilerConeAttributes.RawType in type.attributes) return true
        }
    }
    return false
}

// Raw List uses the Kotlin declaration's Any? upper bound. Raw Class uses
// java.lang.Object, marked flexible by K2 and unmarked in a reflected signature.
internal fun IrType.isNullableRawBound(): Boolean = isNullableAny() && annotations.none { it.isFlexibleNullability() }

internal fun IrAnnotation.isFlexibleNullability(): Boolean =
    classSymbol.owner.classId == StandardClassIds.Annotations.FlexibleNullability

internal fun IrType.mentions(parameter: IrTypeParameter): Boolean = this is IrSimpleType &&
    (classifier == parameter.symbol || arguments.any { it.typeOrNull?.mentions(parameter) == true })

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

    fun supertypes(owner: IrClass, operation: ClassOperation): Set<IrType>? =
        collect(owner, owner.typeParameters.map { it.defaultType }, operation == ClassOperation.ALL_SUPERTYPES)

    // Each direct parent can be replaced independently. Deduplicate inside its closure only.
    fun branches(direct: Collection<IrType>, erased: Boolean): List<Collection<IrType>>? {
        val paths = ArrayList<Collection<IrType>>(direct.size)
        for (edge in direct) {
            val parent = edge.classOrNull?.owner?.classView() ?: return null
            val path = if (erased) {
                val classes = relatedClasses(parent, ClassOperation.ALL_SUPERCLASSES) ?: return null
                classes.map { it.symbol.starProjectedType }
            } else {
                val args = (edge as IrSimpleType).arguments.map { it.typeOrNull ?: return null }
                collect(parent, args, true) ?: return null
            }
            paths.add(listOf(edge) + path)
        }
        return paths
    }

    private fun collect(owner: IrClass, arguments: List<IrType>, transitive: Boolean): Set<IrType>? {
        val types = linkedSetOf<IrType>()
        fun visit(type: IrClass, arguments: List<IrType>): Boolean {
            val parents = type.parents().map { it.substitute(type.typeParameters, arguments) }
            for (superType in parents) {
                val parentClass = superType.classOrNull?.owner ?: return false
                if (parentClass.visibility != PUBLIC || parentClass.isInner) return false
                if (types.add(superType) && transitive) {
                    val args = (superType as IrSimpleType).arguments.map { it.typeOrNull ?: return false }
                    if (!visit(parentClass.classView(), args)) return false
                }
            }
            if (type.symbol != plugin.irBuiltIns.anyClass && type.hasImplicitAny()) {
                types += plugin.irBuiltIns.anyType
            }
            return true
        }
        if (!visit(owner, arguments)) return null
        return types
    }

    fun relatedClasses(owner: IrClass, operation: ClassOperation): Collection<IrClass>? {
        val types = when (operation) {
            ClassOperation.NESTED_CLASSES -> owner.nestedTypes()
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
