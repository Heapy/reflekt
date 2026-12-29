package io.heapy.reflekt.plugin.analysis

import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.impl.buildSimpleType
import org.jetbrains.kotlin.ir.types.impl.makeTypeProjection
import org.jetbrains.kotlin.ir.util.isFromJava
import org.jetbrains.kotlin.types.Variance

internal fun IrFunction.javaDeclaration(): IrSimpleFunction? =
    if (this is IrSimpleFunction && isFakeOverride) inheritedDeclaration()?.takeIf { it.isFromJava() } else null

// Comparable<? super T> already has a contravariant parameter in Kotlin. Follow the
// Java declaration only as far as T, preserving projections in its Kotlin replacement.
internal fun IrType.withJavaVariance(original: IrType?): IrType {
    if (original !is IrSimpleType || this !is IrSimpleType || original.classifier != classifier || arguments.isEmpty())
        return this
    val parameters = (classifier.owner as? IrClass)?.typeParameters ?: return this
    val projections = arguments.mapIndexed { index, argument ->
        if (argument !is IrTypeProjection) return@mapIndexed argument
        val source = original.arguments.getOrNull(index) as? IrTypeProjection ?: return@mapIndexed argument
        val variance = if (parameters.getOrNull(index)?.variance == source.variance) Variance.INVARIANT else argument.variance
        makeTypeProjection(argument.type.withJavaVariance(source.type), variance)
    }
    return buildSimpleType { arguments = projections }
}
