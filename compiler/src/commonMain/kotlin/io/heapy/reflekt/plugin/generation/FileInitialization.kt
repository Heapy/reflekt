package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.multifileFacade
import io.heapy.reflekt.plugin.analysis.staticOwner
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.ir.getJvmNameFromAnnotation
import org.jetbrains.kotlin.backend.jvm.lower.getFileClassInfo
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.name.Name

private val ownerEntry = IrDeclarationOriginImpl("REFLEKT_OWNER_ENTRY", isSynthetic = true)

// A typed FunctionN.invoke checks slots directly. Enter the static owner before the first conversion,
// outside the catch that maps an exception from the target body.
internal fun IrBlockBodyBuilder.prepareStaticArguments(target: IrFunction) {
    if (target !is IrSimpleFunction || target.parameters.isEmpty() || target.fileOrNull == null) return
    val owner = target.staticOwner as? IrDeclarationContainer ?: return
    initializationEntry(owner)?.let { +irCall(it) }
}

// Inlining can erase invokestatic. A copied default can run before the original invokestatic.
// Enter the file's own class first in either case, after validating supplied arguments.
internal fun IrBuilderWithScope.inInitializedFile(target: IrFunction, expression: IrExpression): IrExpression {
    val file = target.parent as? IrFile ?: return expression
    val entry = initializationEntry(file) ?: return expression
    return irBlock(resultType = expression.type) {
        +irCall(entry)
        +expression
    }
}

private fun IrBuilderWithScope.initializationEntry(owner: IrDeclarationContainer): IrSimpleFunction? {
    owner.declarations.firstOrNull { it.origin == ownerEntry }?.let { return it as IrSimpleFunction }
    if (owner is IrFile && owner.declarations.none { it is IrProperty && !it.isConst && it.backingField?.initializer != null }) {
        return null
    }
    val unique = entryName(owner)
    return context.irFactory.buildFun {
        name = Name.identifier(unique)
        origin = ownerEntry
        visibility = DescriptorVisibilities.PRIVATE
        returnType = context.irBuiltIns.unitType
    }.apply {
        parent = owner
        body = DeclarationIrBuilder(context, symbol).irBlockBody {}
        owner.declarations.add(this)
    }
}

private fun entryName(owner: IrDeclarationContainer): String {
    // K2 emits static bridges for companion members after this pass.
    val containers = sequenceOf(owner) + owner.declarations.filterIsInstance<IrClass>().filter { it.isCompanion }
    val names = containers.flatMap { it.declarations }.mapNotNull { declaration ->
        val function = declaration as? IrSimpleFunction ?: (declaration as? IrProperty)?.getter
        function?.getJvmNameFromAnnotation() ?: function?.name?.asString()
    }.toSet()
    // K2 suffixes the private method in a multifile part, but its synthetic accessor keeps the raw name.
    val suffix = if (owner is IrFile && owner.multifileFacade) "\$${owner.getFileClassInfo().fileClassFqName.shortName()}" else ""
    return initializationEntryName(names, suffix)
}

internal fun initializationEntryName(names: Set<String>, suffix: String): String {
    // Each occupied JVM name rules out at most one underscore count.
    var candidate = "\$reflekt\$initialize"
    repeat(names.size + 1) {
        if (candidate !in names && "$candidate$suffix" !in names && "access\$$candidate" !in names) return candidate
        candidate += "_"
    }
    error("No initialization entry available among ${names.size} JVM names")
}
