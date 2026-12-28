package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.*
import java.lang.annotation.RetentionPolicy
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.jvm.ir.getJvmAnnotationRetention
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.INTERNAL
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PRIVATE
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.descriptors.Modality
import io.heapy.reflekt.plugin.recognition.*
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrAnnotationContainer
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isArray
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.load.java.JavaDescriptorVisibilities.PACKAGE_VISIBILITY

internal fun IrClass.defaultConstructor(): IrConstructor? =
    constructors.singleOrNull { candidate -> candidate.parameters.all { it.defaultValue != null } }

internal fun IrClass.abstractCreation(): Int {
    if (kind != ClassKind.CLASS || isInner || modality != Modality.ABSTRACT && modality != Modality.SEALED) return 0
    val ctor = defaultConstructor() ?: return 0
    val flags = FunctionModifiers(ctor.modifierBits(property = null))
    return if (flags.requiresAccess(defaults = ctor.parameters.isNotEmpty())) CLASS_INACCESSIBLE_CREATOR
    else CLASS_ABSTRACT_CREATOR
}

internal fun IrClass.modifierBits(): Int {
    // IR describes the implementation. Kotlin metadata declares enums and annotations final,
    // even if individual entries have bodies or implement abstract members.
    val effective = when {
        origin == IrDeclarationOrigin.IR_EXTERNAL_JAVA_DECLARATION_STUB -> modality
        kind == ClassKind.ENUM_CLASS || kind == ClassKind.ANNOTATION_CLASS -> Modality.FINAL
        else -> modality
    }
    var flags = when (effective) {
        Modality.ABSTRACT -> CLASS_ABSTRACT
        Modality.SEALED -> CLASS_SEALED
        Modality.FINAL -> CLASS_FINAL
        Modality.OPEN -> CLASS_OPEN
    }
    flags = flags or when (kind) {
        ClassKind.CLASS -> if (modality == Modality.ABSTRACT || modality == Modality.SEALED) 0 else CLASS_CONCRETE
        ClassKind.OBJECT -> CLASS_OBJECT
        ClassKind.ENUM_CLASS -> CLASS_ENUM
        else -> 0
    }
    if (isData) flags = flags or CLASS_DATA
    if (isCompanion) flags = flags or CLASS_COMPANION
    if (isFun) flags = flags or CLASS_FUN
    if (isInner) flags = flags or CLASS_INNER
    if (isValue) flags = flags or CLASS_VALUE
    return flags
}

// Kotlin emits a public JVM field for an internal companion, even after a query-only rebuild.
internal fun IrClass.hasAccessibleCompanionField(): Boolean = visibility == PUBLIC || visibility == INTERNAL

internal fun IrClass.companionDeclaration() = declarations.singleOrNull { it is IrClass && it.isCompanion } as? IrClass

internal fun IrClass.hasClassAnnotationTable() = !isExternal && kind != ClassKind.ANNOTATION_CLASS

// A class literal copied out of its declaring file can fail IR validation or JVM access checks.
internal fun IrClass.hasPrivateDefault(): Boolean =
    kind == ClassKind.ANNOTATION_CLASS && annotationConstructor()?.parameters?.any {
        it.defaultValue?.expression?.containsPrivateType() == true
    } == true

internal fun IrClass.needsAnnotationAccessor(access: AnnotationAccess): Boolean {
    if (!hasClassAnnotationTable()) return false
    var required = false
    for (annotation in annotations) {
        val type = annotation.classSymbol.owner
        if (!type.isRuntimeAnnotation()) continue
        if (access.constructor(annotation) == null) return false
        // On a query-only edit K2 reloads Array<T>::class in the annotation as T::class.
        // A public nested annotation can also have a private enclosing type, outside the index traversal.
        if (type.hasPrivateOwner() || annotation.containsPrivateType() || annotation.referencesClass { it.classType.isArray() }) {
            required = true
        }
    }
    return required
}

// An Array<Private>::class literal checks access to its component as well.
private fun IrClassReference.literalClass(): IrClass? {
    var type = classType
    while (type.isArray()) {
        // A binary annotation default can expose Array::class without a component argument.
        type = (type as IrSimpleType).arguments.singleOrNull()?.typeOrNull ?: return symbol.owner as? IrClass
    }
    return type.classOrNull?.owner ?: symbol.owner as? IrClass
}

internal fun IrClass.hasPrivateOwner(from: IrFile? = null, record: (IrClass) -> Unit = {}): Boolean =
    generateSequence(this) { it.parent as? IrClass }.any {
        record(it)
        it.visibility == PRIVATE || it.visibility == PACKAGE_VISIBILITY &&
            (from == null || it.getPackageFragment().packageFqName != from.packageFqName)
    }

internal fun IrExpression.containsPrivateType(record: (IrClass) -> Unit = {}): Boolean =
    referencesClass { it.literalClass()?.hasPrivateOwner(record = record) == true }

internal fun IrExpression.referencesClass(test: (IrClassReference) -> Boolean): Boolean = when (this) {
    is IrClassReference -> test(this)
    is IrAnnotation -> argumentMapping.values.any { it?.referencesClass(test) == true }
    is IrConstructorCall -> arguments.any { it?.referencesClass(test) == true }
    is IrVararg -> elements.any { it is IrExpression && it.referencesClass(test) }
    else -> false
}

internal fun IrClass.isRuntimeAnnotation() = getJvmAnnotationRetention() == RetentionPolicy.RUNTIME

internal fun IrAnnotationContainer.hasBinaryAnnotations() =
    annotations.any { it.classSymbol.owner.getJvmAnnotationRetention() != RetentionPolicy.SOURCE }

internal fun IrClass.annotationConstructor() = if (visibility == PUBLIC && !isFromJava()) primaryConstructor else null

// Only collapse the exact T::class.java.kotlin chain. A computed Class must still be evaluated.
internal fun ReflectionRecognizer.liteLiteral(call: IrCall): IrClassReference? {
    val lite = call.arguments.firstOrNull() as? IrCall ?: return null
    val getter = call.symbol.owner
    if (getter.parentClassOrNull?.fqNameWhenAvailable?.asString() != "kotlinx.reflect.lite.KClass") return null
    if ((recognize(lite)?.rule as? Rule.Helper)?.literal != LiteralOperation.LITE_CLASS) return null
    return lite.javaLiteral()
}

internal fun IrCall.javaLiteral(): IrClassReference? {
    val java = arguments.singleOrNull() as? IrCall ?: return null
    val literal = java.arguments.singleOrNull() as? IrClassReference ?: return null
    if (java.symbol.owner.correspondingPropertySymbol?.owner?.fqNameWhenAvailable?.asString() !=
        "kotlin.jvm.java") return null
    return literal
}

internal fun ReflectionRecognizer.literalClass(
    call: IrCall, operation: ReflectionOperation, lite: IrClassReference?,
): IrClass? {
    val receiver = lite ?: call.arguments.firstOrNull()
    val symbol = when {
        receiver is IrClassReference -> receiver.symbol as? IrClassSymbol
        operation.surface == Surface.DSL && receiver is IrGetObjectValue -> call.typeArguments.firstOrNull()?.classOrNull
        // Recognize the original DSL literal without discarding a computed Reflekt receiver.
        receiver is IrCall && receiver.arguments.singleOrNull() is IrGetObjectValue &&
            recognize(receiver)?.rule == Rule.Intrinsic.CLASS_OF -> receiver.typeArguments.singleOrNull()?.classOrNull
        else -> null
    }
    val type = symbol?.owner ?: return null
    if (type.isLocal || type.fqNameWhenAvailable?.asString()?.startsWith("kotlin.") != false) return null
    return type
}

/** Ordered closure for both index generation and portable catalogs. */
internal fun IrPluginContext.ancestry(root: IrClass, file: IrFile): Set<IrClass> {
    val result = linkedSetOf<IrClass>()
    fun visit(type: IrClass) {
        if (!result.add(type)) return
        if (type !== root || type.fileOrNull !== file) recordLookup(type, file)
        type.superTypes.forEach { it.classOrNull?.owner?.let(::visit) }
    }
    visit(root)
    result += irBuiltIns.anyClass.owner
    return result
}
