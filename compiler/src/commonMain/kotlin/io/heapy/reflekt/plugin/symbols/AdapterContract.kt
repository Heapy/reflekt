package io.heapy.reflekt.plugin.symbols

import io.heapy.reflekt.plugin.recognition.TypeArguments
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrTypeParameter
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import org.jetbrains.kotlin.ir.util.resolveFakeOverrideMaybeAbstract

/** Match the consumer's adapter against the declaration that supplied the registered operation. */
internal fun IrSimpleFunction.acceptsAdapterCall(operation: IrSimpleFunction, mode: TypeArguments): Boolean {
    val source = operation.resolveFakeOverrideMaybeAbstract() ?: operation
    if (!isRuntimeVisible() || isSuspend != source.isSuspend || parameters.size != source.parameters.size) return false
    val variables = when (mode) {
        TypeArguments.COPY, TypeArguments.ERASED_CAST -> source.typeParameters
        TypeArguments.RECEIVER -> source.parentClassOrNull?.typeParameters ?: return false
        TypeArguments.NARROW_RESULT -> emptyList()
    }
    val types = AdapterTypes(variables, typeParameters)
    if (!types.boundsMatch()) return false
    for (i in parameters.indices) {
        val input = source.parameters[i]
        val target = parameters[i]
        if (target.kind != IrParameterKind.Regular || !types.match(input.type, target.type) ||
            (input.varargElementType == null) != (target.varargElementType == null) ||
            input.defaultValue != null && target.defaultValue == null) return false
    }
    return if (mode == TypeArguments.NARROW_RESULT) returnType.isNullableAny()
    else types.match(source.returnType, returnType)
}

// Type parameter symbols belong to their declarations. Match the forwarded slots by position.
private class AdapterTypes(private val source: List<IrTypeParameter>, private val target: List<IrTypeParameter>) {
    fun boundsMatch(): Boolean = source.size == target.size && source.indices.all { i ->
        val left = source[i]
        val right = target[i]
        left.isReified == right.isReified && left.superTypes.size == right.superTypes.size &&
            left.superTypes.indices.all { match(left.superTypes[it], right.superTypes[it]) }
    }

    fun match(left: IrType, right: IrType): Boolean {
        if (left == right) return true
        if (left !is IrSimpleType || right !is IrSimpleType || left.nullability != right.nullability) return false
        val variable = left.classifier.owner as? IrTypeParameter
        val key = if (variable == null) left.classifier else target.getOrNull(source.indexOf(variable))?.symbol
        return right.classifier == key && left.arguments.size == right.arguments.size &&
            left.arguments.indices.all { projection(left.arguments[it], right.arguments[it]) }
    }

    private fun projection(left: IrTypeArgument, right: IrTypeArgument): Boolean {
        if (left !is IrTypeProjection) return right is IrStarProjection
        // A non-generic bridge sees KProperty<*> even though the member declares KProperty<V>.
        val variable = left.type.classifierOrNull?.owner as? IrTypeParameter
        if (variable != null && variable !in source) return right is IrStarProjection
        return right is IrTypeProjection && left.variance == right.variance && match(left.type, right.type)
    }
}
