package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.ClassModifiers
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import io.heapy.reflekt.plugin.recognition.*
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.*

internal fun IrClass.modifierBits(): Int {
    var flags = when (modality) {
        Modality.ABSTRACT -> ClassModifiers.ABSTRACT
        Modality.SEALED -> ClassModifiers.SEALED
        Modality.FINAL -> ClassModifiers.FINAL
        Modality.OPEN -> ClassModifiers.OPEN
    }
    flags = flags or when (kind) {
        ClassKind.CLASS -> if (modality == Modality.ABSTRACT || modality == Modality.SEALED) 0 else ClassModifiers.CONCRETE
        ClassKind.OBJECT -> ClassModifiers.OBJECT
        ClassKind.ENUM_CLASS -> ClassModifiers.ENUM
        else -> 0
    }
    if (isData) flags = flags or ClassModifiers.DATA
    if (isCompanion) flags = flags or ClassModifiers.COMPANION
    if (isFun) flags = flags or ClassModifiers.FUN
    if (isInner) flags = flags or ClassModifiers.INNER
    if (isValue) flags = flags or ClassModifiers.VALUE
    return flags
}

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
