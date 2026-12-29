package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*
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
    val arguments = if (platform) path.bindings() else null
    return InheritedSignature(source, this, rebind, arguments)
}

internal class InheritedSignature(
    val declaration: IrSimpleFunction, method: IrSimpleFunction,
    private val rebindMethod: Boolean, classArguments: List<IrType>?,
) {
    private val parameters = declaration.parentAsClass.typeParameters + declaration.typeParameters
    private val arguments = classArguments?.plus(method.typeParameters.map { it.defaultType })
    private val java = declaration.isFromJava()

    fun resolve(actual: IrType, original: IrType): IrType {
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

internal fun IrType.inheritedType(original: IrType?, signature: InheritedSignature?): IrType =
    if (signature == null || original == null) this else signature.resolve(this, original)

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
private fun IrType.javaType(): IrType {
    if (this !is IrSimpleType) return this
    // Substituting a variable also copies its flexible marker to the replacement.
    (classifier.owner as? IrTypeParameter)?.let { return it.defaultType }
    val nested = arguments.map {
        if (it is IrTypeProjection) makeTypeProjection(it.type.javaType(), it.variance) else it
    }
    return buildSimpleType {
        nullability = SimpleTypeNullability.DEFINITELY_NOT_NULL
        arguments = nested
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
