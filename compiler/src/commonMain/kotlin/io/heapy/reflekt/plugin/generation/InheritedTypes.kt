package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.impl.IrStarProjectionImpl
import org.jetbrains.kotlin.ir.types.impl.buildSimpleType
import org.jetbrains.kotlin.ir.types.impl.makeTypeProjection
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.types.Variance

internal fun IrFunction.inheritedSignature(): InheritedSignature? {
    if (this !is IrSimpleFunction || !isFakeOverride) return null
    val source = inheritedDeclaration() ?: return null
    val owner = source.parentAsClass
    val path = if (owner.typeParameters.isEmpty()) emptyList() else parentAsClass.inheritancePath(owner).orEmpty()
    val platform = source.isFromJava() || path.any { it.classOrNull?.owner?.isFromJava() == true }
    val rebind = substituteDeclarationVariance && typeParameters.isNotEmpty()
    if (!platform && !rebind && !(substituteDeclarationVariance && owner.typeParameters.isNotEmpty())) return null
    return InheritedSignature(source, this, rebind, path.takeIf { platform })
}

internal class InheritedSignature(
    val declaration: IrSimpleFunction, method: IrSimpleFunction,
    private val rebindMethod: Boolean, path: List<IrSimpleType>?,
) {
    private val parameters = declaration.parentAsClass.typeParameters + declaration.typeParameters
    private val arguments = path?.bindings()?.plus(method.typeParameters.map { it.defaultType })
    private val java = declaration.isFromJava()
    private val erased = java && path.orEmpty().hasRawJavaParent()

    fun resolve(actual: IrType, original: IrType, bound: Boolean): IrType {
        if (erased && (!bound || legacyRawBounds))
            return actual.javaType(erased = !original.isRawJavaType())
        val type = if (arguments == null || arguments.size != parameters.size) actual
            else (if (java) original.javaType() else original).substitute(parameters, arguments)
        // Full 2.4 revisits the replacements when rebinding method parameters.
        return when {
            rebindMethod -> type.withInheritedVariance(type)
            java || substituteDeclarationVariance -> type.withInheritedVariance(original)
            else -> type
        }
    }
}

internal fun IrType.inheritedType(original: IrType?, signature: InheritedSignature?, bound: Boolean = false): IrType =
    if (signature == null || original == null) this else signature.resolve(this, original, bound)

private fun List<IrSimpleType>.bindings(): List<IrType>? {
    var parent: IrClass? = null
    var arguments = emptyList<IrType>()
    for (edge in this) {
        val child = parent
        if (child != null && child.typeParameters.size != arguments.size) return null
        arguments = edge.arguments.map {
            val type = it.typeOrNull ?: return null
            val declared = if (child?.isFromJava() == true) type.javaType() else type
            if (child == null) declared else declared.substitute(child.typeParameters, arguments)
        }
        parent = edge.classOrNull?.owner
    }
    return arguments
}

// Clear Java enhancement before substituting the Kotlin argument. Only the
// argument can supply a written question mark, including inside arrays or bounds.
private fun IrType.javaType(erased: Boolean = false): IrType {
    if (this !is IrSimpleType) return this
    // Substituting a variable also copies its flexible marker to the replacement.
    (classifier.owner as? IrTypeParameter)?.let { return it.defaultType }
    val raw = if (isRawJavaType()) classOrNull?.owner else null
    val nested = arguments.mapIndexed { index, argument ->
        if (argument !is IrTypeProjection) return@mapIndexed argument
        val parameter = raw?.typeParameters?.getOrNull(index)
        if (parameter == null) makeTypeProjection(argument.type.javaType(erased), argument.variance)
        else argument.rawProjection(parameter, erased)
    }
    return buildSimpleType {
        nullability = SimpleTypeNullability.DEFINITELY_NOT_NULL
        arguments = nested
    }
}

private fun IrTypeProjection.rawProjection(parameter: IrTypeParameter, erased: Boolean): IrTypeArgument {
    val bound = parameter.superTypes.firstOrNull()
    // Full 2.4 breaks cycles at the raw parameter itself. Full 2.5 keeps
    // the outer bound and projects its arguments, as for other raw bounds.
    if (legacyRawBounds && !erased && bound?.mentions(parameter) == true) return IrStarProjectionImpl
    return makeTypeProjection(type.rawBound(bound as? IrSimpleType), variance)
}

private fun IrType.rawBound(declared: IrSimpleType?): IrType {
    if (this !is IrSimpleType || isNullableRawBound()) return this
    val projections = arguments.mapIndexed { index, argument ->
        val source = declared?.arguments?.getOrNull(index)?.typeOrNull
        if (legacyRawBounds && source?.classifierOrNull?.owner is IrTypeParameter && argument is IrTypeProjection)
            makeTypeProjection(argument.type.rawBound(null), argument.variance)
        else IrStarProjectionImpl
    }
    return buildSimpleType {
        nullability = SimpleTypeNullability.DEFINITELY_NOT_NULL
        arguments = projections
    }
}

// A projection such as Comparable<in T> already follows the classifier's variance.
// Stop at the variables in the source so a replacement keeps its own projections.
private fun IrType.withInheritedVariance(original: IrType?): IrType {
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
