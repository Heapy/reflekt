package io.heapy.reflekt.metadata

import io.heapy.reflekt.invocation.*
import kotlin.jvm.internal.TypeReference
import kotlin.reflect.*

/** A missing compile-only classifier does not invalidate its owner's other signatures. */
internal class MissingType(failure: NoClassDefFoundError, override val isMarkedNullable: Boolean) : KType {
    private val binaryName = if (failure.cause is ClassNotFoundException)
        failure.cause?.message ?: failure.message?.replace('/', '.') ?: throw failure
    else throw failure
    private val descriptor = failure.message
    override val classifier: KClassifier? get() = null
    override val arguments: List<KTypeProjection> get() = emptyList()
    override val annotations: List<Annotation> get() = emptyList()

    fun missingClass(): Nothing = throw ClassNotFoundException(binaryName)
    fun missingArgument(): Nothing = throw TypeNotPresentException(binaryName, ClassNotFoundException(binaryName))
    fun missingSibling(): Nothing = throw NoClassDefFoundError(descriptor).initCause(ClassNotFoundException(binaryName))
}

// JVM lookup resolves a class's method and constructor descriptors separately.
// Generic arguments only affect their own caller. Check the actual type positions,
// since array class literals and their component classes can report different names.
internal object MissingSignatures {
    private fun KType.nestedMissing(): MissingType? = when (this) {
        is MissingType -> this
        is TypeReference -> arguments.firstNotNullOfOrNull { it.type?.nestedMissing() }
        else -> null
    }

    // The first bound determines the JVM descriptor. F-bounds such as T : Comparable<T>
    // stop at the class, before walking its type arguments.
    private fun KType.missingErasure(): MissingType? {
        val parameter = classifier as? KTypeParameter ?: return this as? MissingType
        return parameter.upperBounds.firstOrNull()?.missingErasure()
    }

    private fun GeneratedFunction.erasedMissing() =
        signature.arguments.firstNotNullOfOrNull { it.type?.missingErasure() }

    fun link(builder: MetadataBuilder, jvm: Boolean) {
        var method: MissingType? = null
        var constructor: MissingType? = null
        for (row in builder.functions.values) {
            val missing = row.erasedMissing() ?: continue
            if (row.isConstructor) constructor = constructor ?: missing else method = method ?: missing
        }
        fun attach(row: GeneratedFunction): GeneratedFunction {
            val group = if (row.isConstructor) constructor else method
            val error = row.erasedMissing()?.let { it::missingClass }
                ?: group?.let { it::missingSibling }
                ?: (row.signature.nestedMissing() ?: row.variables.firstNotNullOfOrNull { variable ->
                    variable.upperBounds.firstNotNullOfOrNull { it.nestedMissing() }
                })?.let { it::missingArgument }
                ?: return row
            val slots = row.slots.map { it as ParameterMetadata }
            val headers = CallerHeaders(row.signature, row.isConstructor,
                slots.firstOrNull()?.kind == KParameter.Kind.INSTANCE, jvm, error)
            val inputs = if (!jvm) row.slots else MemberAnnotations.snapshotParameters(slots, row.bits, null, null, headers)
            return GeneratedFunction(row.reference, row.signature, row.bits, row.metadata, row.generics,
                row.body, inputs, row.getterAnnotations, row.delegate, headers)
        }
        builder.functions.replaceAll { _, row -> attach(row) }
        builder.setters.replaceAll { _, row -> attach(row) }
    }
}
