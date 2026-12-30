package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.IrTypeProjection
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable

// A sibling file can be a binary stub during incremental compilation.
internal fun IrClass.mayBeMissing(parent: IrDeclarationParent): Boolean =
    fileOrNull == null || fileOrNull !== (parent as? IrDeclaration)?.fileOrNull

internal fun IrClass.isOptionalClassifier(parent: IrDeclarationParent): Boolean {
    if (!mayBeMissing(parent)) return false
    val name = fqNameWhenAvailable?.asString() ?: return false
    return !name.startsWith("kotlin.") && !name.startsWith("java.lang.")
}

internal fun IrType.hasOptionalClassifier(parent: IrDeclarationParent): Boolean {
    if (this !is IrSimpleType) return false
    val type = classifier.owner as? IrClass ?: return false
    return type.isOptionalClassifier(parent) || arguments.any { it is IrTypeProjection && it.type.hasOptionalClassifier(parent) }
}
