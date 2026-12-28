package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.*
import org.jetbrains.kotlin.backend.jvm.ir.getJvmAnnotationRetention
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.fir.generatedContextParameterName
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.SpecialNames
import java.lang.annotation.RetentionPolicy

/** Map physical slots in invocation order. Only named context and value parameters expose names. */
internal enum class ParameterRole(val bits: Int, val named: Boolean = false) {
    INSTANCE(PARAMETER_INSTANCE),
    EXTENSION(PARAMETER_EXTENSION),
    VALUE(PARAMETER_VALUE, named = true),
    CONTEXT(PARAMETER_CONTEXT, named = true),
}

internal val IrParameterKind.indexRole: ParameterRole
    get() = when (this) {
        IrParameterKind.DispatchReceiver -> ParameterRole.INSTANCE
        IrParameterKind.ExtensionReceiver -> ParameterRole.EXTENSION
        IrParameterKind.Regular -> ParameterRole.VALUE
        IrParameterKind.Context -> ParameterRole.CONTEXT
    }

internal fun IrSimpleFunction.hasContextSlots(): Boolean = parameters.any { it.kind == IrParameterKind.Context }

internal fun IrSimpleFunction.hasPropertyShape(): Boolean =
    parameters.count { it.kind != IrParameterKind.Context } <= 2 && typeParameters.none { it.isReified }

internal val IrValueParameter.indexName: String?
    get() {
        // K2 serializes an implicit setter parameter as "value" when its annotations survive in the binary.
        if (name == SpecialNames.IMPLICIT_SET_PARAMETER &&
            annotations.any { it.classSymbol.owner.getJvmAnnotationRetention() != RetentionPolicy.SOURCE }
        ) return StandardNames.DEFAULT_VALUE_PARAMETER.asString()
        if (!kind.indexRole.named || name.isSpecial) return null
        return if (kind == IrParameterKind.Context && hasGeneratedName()) null else name.asString()
    }

// A backtick-quoted identifier can have the same spelling as FIR's synthetic name for '_'.
private fun IrValueParameter.hasGeneratedName(): Boolean {
    // Fake overrides have no FIR source. The original slot also survives type substitution.
    val function = (parent as? IrSimpleFunction)?.resolveFakeOverrideMaybeAbstract() ?: return false
    val slots = (function.correspondingPropertySymbol?.owner?.metadata as? FirMetadataSource.Property)?.fir?.contextParameters
        ?: (function.metadata as? FirMetadataSource.Function)?.fir?.contextParameters
        ?: return false
    val slot = slots.getOrNull(indexInParameters - if (function.dispatchReceiverParameter != null) 1 else 0)
    return slot?.generatedContextParameterName != null
}

private val jvmStatic = FqName("kotlin.jvm.JvmStatic")

// Serialization emits a JVM static method as a Kotlin member. Full and Lite expose and check
// its INSTANCE slot, but the JVM target only consumes the following value parameters.
internal val IrFunction.implicitDispatchReceiver: IrValueParameter?
    get() = if (dispatchReceiverParameter == null && origin.name == "KOTLINX_SERIALIZATION" &&
        this is IrSimpleFunction && hasAnnotation(jvmStatic)) parentClassOrNull?.thisReceiver else null

internal val IrFunction.reflectionParameters: List<IrValueParameter>
    get() = implicitDispatchReceiver?.let { listOf(it) + parameters } ?: parameters

internal fun IrValueParameter.isObjectReceiver(): Boolean {
    if (kind != IrParameterKind.DispatchReceiver) return false
    val fn = parent as? IrSimpleFunction ?: return false
    val owner = fn.parentClassOrNull ?: return false
    return owner.kind == ClassKind.OBJECT && !owner.isCompanion && fn.hasAnnotation(jvmStatic)
}

/** Substitution changes the Kotlin signature of a fake override without adding a JVM method. */
internal fun IrFunction.invocationTarget(): IrFunction =
    if (this is IrSimpleFunction && isFakeOverride) resolveFakeOverrideOrSelf() else this

internal fun IrFunction.differentErasure(visible: IrFunction, index: Int): IrClass? {
    if (this == visible) return null
    val parameter = visible.parameters[index]
    val expected = if (parameter.kind == IrParameterKind.DispatchReceiver && visible.isFakeOverride)
        visible.parentAsClass.symbol else parameter.type.eraseTypeParameters().classOrNull
    return parameters[index].type.eraseTypeParameters().classOrNull?.takeUnless { it == expected }?.owner
}

internal fun IrValueParameter.modifierBits(): Int {
    var bits = kind.indexRole.bits
    if (hasDefaultValue()) {
        bits = bits or PARAMETER_OPTIONAL
        if (defaultValue == null && (parent as? IrSimpleFunction)?.isFakeOverride == false) {
            bits = bits or PARAMETER_OVERRIDE_DEFAULT
        }
    }
    if (varargElementType != null) bits = bits or PARAMETER_VARARG
    if (isObjectReceiver()) bits = bits or PARAMETER_OBJECT_RECEIVER
    if (type.hasExtensionType()) bits = bits or PARAMETER_MARKED_TYPE
    return bits
}
