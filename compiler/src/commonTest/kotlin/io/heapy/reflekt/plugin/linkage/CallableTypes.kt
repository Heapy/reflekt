package io.heapy.reflekt.plugin.linkage

import io.heapy.reflekt.plugin.recognition.TypeArguments
import kotlin.metadata.*

/** A callable's Kotlin types before the IR key erases projections, nullability and type parameter identity. */
internal class CallableTypes(
    private val owner: KmClass?,
    private val variables: List<KmTypeParameter>,
    private val receiver: KmType?,
    private val inputs: List<KmType>,
    private val result: KmType,
) {
    private val dispatch = owner?.typeParameters.orEmpty()

    fun contract(bridge: TypeArguments? = null): TypeContract {
        val parameters = when (bridge) {
            null -> dispatch + variables
            TypeArguments.COPY, TypeArguments.ERASED_CAST -> variables
            TypeArguments.RECEIVER -> dispatch
            TypeArguments.NARROW_RESULT -> emptyList()
        }
        val ids = parameters.map { it.id }
        val bounds = parameters.map { parameter ->
            Bounds(parameter.isReified, parameter.upperBounds.map { it.canonical(ids) })
        }
        val arguments = buildList {
            owner?.let { add(it.dispatchType()) }
            receiver?.let { add(it) }
            addAll(inputs)
        }.map { it.canonical(ids) }
        val output = if (bridge == TypeArguments.NARROW_RESULT) {
            KmType().apply {
                classifier = KmClassifier.Class("kotlin/Any")
                isNullable = result.isNullable
            }
        } else result.canonical(ids)
        return TypeContract(bounds, arguments, output)
    }
}

internal data class Bounds(val reified: Boolean, val upper: List<KmType>)
internal data class TypeContract(val bounds: List<Bounds>, val arguments: List<KmType>, val result: KmType) {
    override fun toString() = buildString {
        if (bounds.isNotEmpty()) append(bounds.mapIndexed { i, bound ->
            val constraints = bound.upper.joinToString(" & ") { it.render() }
            (if (bound.reified) "reified " else "") + "T$i" + if (constraints.isEmpty()) "" else " : $constraints"
        }.joinToString(", ", "<", ">"))
        append(arguments.joinToString(", ", "(", ")") { it.render() })
        append(" -> ").append(result.render())
    }
}

private fun KmType.render(): String = buildString {
    if (isSuspend) append("suspend ")
    outerType?.let { append(it.render()).append('.') }
    val parameter = classifier as? KmClassifier.TypeParameter
    append(if (parameter == null) classifierName() else "T${parameter.id}")
    if (arguments.isNotEmpty()) append(arguments.joinToString(", ", "<", ">") { (variance, type) ->
        val prefix = if (variance == null || variance == KmVariance.INVARIANT) "" else variance.name.lowercase() + " "
        prefix + (type?.render() ?: "*")
    })
    if (isNullable) append('?')
    if (isDefinitelyNonNull) append(" & Any")
    flexibleTypeUpperBound?.let { append("..").append(it.type.render()) }
}

private fun KmClass.dispatchType() = KmType().apply {
    classifier = KmClassifier.Class(name)
    for (parameter in typeParameters) {
        val type = KmType().apply { classifier = KmClassifier.TypeParameter(parameter.id) }
        arguments += KmTypeProjection(KmVariance.INVARIANT, type)
    }
}

// Compare expanded Kotlin types structurally. Parameter IDs belong to one metadata declaration.
// COPY on a generic member and NARROW_RESULT on a cast do not forward receiver type arguments.
private fun KmType.canonical(ids: List<Int>): KmType {
    val source = this
    return KmType().apply {
        classifier = when (val type = source.classifier) {
            is KmClassifier.TypeParameter -> KmClassifier.TypeParameter(ids.indexOf(type.id).also { require(it >= 0) })
            else -> type
        }
        isNullable = source.isNullable
        isDefinitelyNonNull = source.isDefinitelyNonNull
        isSuspend = source.isSuspend
        outerType = source.outerType?.canonical(ids)
        flexibleTypeUpperBound = source.flexibleTypeUpperBound?.let {
            KmFlexibleTypeUpperBound(it.type.canonical(ids), it.typeFlexibilityId)
        }
        for (argument in source.arguments) {
            val id = argument.type?.classifier as? KmClassifier.TypeParameter
            arguments += if (id != null && id.id !in ids) KmTypeProjection.STAR
            else argument.copy(type = argument.type?.canonical(ids))
        }
    }
}
