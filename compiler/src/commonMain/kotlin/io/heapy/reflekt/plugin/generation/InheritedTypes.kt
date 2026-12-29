package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.redundantProjection
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.impl.buildSimpleType
import org.jetbrains.kotlin.ir.types.impl.makeTypeProjection
import org.jetbrains.kotlin.types.Variance

// A projection such as Comparable<in T> already follows the classifier's variance.
// Stop at the variables in the source so a replacement keeps its own projections.
internal fun IrType.withInheritedVariance(original: IrType?): IrType {
    if (original !is IrSimpleType || this !is IrSimpleType || original.classifier != classifier || arguments.isEmpty())
        return this
    val projections = arguments.mapIndexed { index, argument ->
        if (argument !is IrTypeProjection) return@mapIndexed argument
        val source = original.arguments.getOrNull(index) as? IrTypeProjection ?: return@mapIndexed argument
        val variance = if (original.redundantProjection(index)) Variance.INVARIANT else argument.variance
        makeTypeProjection(argument.type.withInheritedVariance(source.type), variance)
    }
    return buildSimpleType { arguments = projections }
}
