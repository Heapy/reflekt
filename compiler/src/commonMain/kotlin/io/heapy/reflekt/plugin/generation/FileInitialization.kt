package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.ir.getJvmNameFromAnnotation
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.name.Name

private val fileEntry = IrDeclarationOriginImpl("REFLEKT_FILE_ENTRY", isSynthetic = true)

// Inlining can erase invokestatic. A copied default can run before the original invokestatic.
// Enter the file's own class first in either case, after validating supplied arguments.
internal fun IrBuilderWithScope.inInitializedFile(target: IrFunction, expression: IrExpression): IrExpression {
    val file = target.parent as? IrFile ?: return expression
    val entry = file.declarations.firstOrNull { it.origin == fileEntry } as? IrSimpleFunction
        ?: createFileEntry(file) ?: return expression
    return irBlock(resultType = expression.type) {
        +irCall(entry)
        +expression
    }
}

private fun IrBuilderWithScope.createFileEntry(file: IrFile): IrSimpleFunction? {
    if (file.declarations.none { it is IrProperty && !it.isConst && it.backingField?.initializer != null }) return null
    val names = file.declarations.filterIsInstance<IrSimpleFunction>().map { it.getJvmNameFromAnnotation() ?: it.name.asString() }.toSet()
    val unique = generateSequence("\$reflekt\$initialize") { it + "_" }.first { it !in names && "access\$$it" !in names }
    return context.irFactory.buildFun {
        name = Name.identifier(unique)
        origin = fileEntry
        visibility = DescriptorVisibilities.PRIVATE
        returnType = context.irBuiltIns.unitType
    }.apply {
        parent = file
        body = DeclarationIrBuilder(context, symbol).irBlockBody {}
        file.declarations.add(this)
    }
}
