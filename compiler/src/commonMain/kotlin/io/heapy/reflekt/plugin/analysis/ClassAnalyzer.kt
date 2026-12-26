package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.ClassModifiers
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
internal fun liteLiteral(call: IrCall): IrClassReference? {
    val lite = call.arguments.firstOrNull() as? IrCall ?: return null
    val java = lite.arguments.singleOrNull() as? IrCall ?: return null
    val literal = java.arguments.singleOrNull() as? IrClassReference ?: return null
    val getter = call.symbol.owner
    if (getter.parentClassOrNull?.fqNameWhenAvailable?.asString() != "kotlinx.reflect.lite.KClass") return null
    if (lite.symbol.owner.correspondingPropertySymbol?.owner?.fqNameWhenAvailable?.asString() !=
        "kotlinx.reflect.lite.jvm.kotlin") return null
    if (java.symbol.owner.correspondingPropertySymbol?.owner?.fqNameWhenAvailable?.asString() !=
        "kotlin.jvm.java") return null
    return literal
}

internal fun literalClass(
    call: IrCall, operation: ReflectionOperation, lite: IrClassReference?,
): IrClass? {
    val receiver = lite ?: call.arguments.firstOrNull()
    val dsl = operation.surface == Surface.DSL && receiver is IrGetObjectValue
    if (!dsl && receiver !is IrClassReference) return null
    val symbol = if (dsl) call.typeArguments.firstOrNull()?.classOrNull
        else (receiver as IrClassReference).symbol as? IrClassSymbol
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
