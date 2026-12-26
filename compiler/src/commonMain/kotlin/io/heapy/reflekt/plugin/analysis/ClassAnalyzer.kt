package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.ClassModifiers
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.declarations.IrClass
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
