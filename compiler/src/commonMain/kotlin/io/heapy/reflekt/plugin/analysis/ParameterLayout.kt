package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.*
import org.jetbrains.kotlin.backend.jvm.InlineClassAbi
import org.jetbrains.kotlin.builtins.StandardNames
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.fir.backend.FirMetadataSource
import org.jetbrains.kotlin.fir.generatedContextParameterName
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.SpecialNames
import org.jetbrains.kotlin.name.StandardClassIds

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
        if (name == SpecialNames.IMPLICIT_SET_PARAMETER) return setterParameterName()
        if (!kind.indexRole.named || name.isSpecial) return null
        return if (kind == IrParameterKind.Context && hasGeneratedName()) null else name.asString()
    }

// A distinct visibility or parameter annotations give a default setter its own
// parameter in Kotlin metadata. A delegated setter keeps its synthetic name.
private fun IrValueParameter.setterParameterName(): String? {
    val method = (parent as? IrSimpleFunction)?.resolveFakeOverrideMaybeAbstract() ?: return null
    val property = method.correspondingPropertySymbol?.owner ?: return null
    if (property.isDelegated || (method.visibility == property.visibility && !hasBinaryAnnotations())) return null
    return StandardNames.DEFAULT_VALUE_PARAMETER.asString()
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

internal fun IrProperty.isStaticObjectProperty(): Boolean {
    val owner = parentClassOrNull ?: return false
    return owner.kind == ClassKind.OBJECT && !owner.isCompanion && hasAnnotation(jvmStatic)
}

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

internal fun IrFunction.invocationTarget(): IrFunction {
    if (this !is IrSimpleFunction || !isFakeOverride) return this
    // An abstract fake override has no JVM method of its own. Its declaring
    // interface still owns the erased receiver and argument descriptors.
    val target = resolveFakeOverrideOrSelf()
    return if (target.isFakeOverride) inheritedDeclaration() ?: target else target
}

// The use of T & Any is non-null, but its JVM signature still follows the original upper bound.
// Widening and unboxing before the call would hide the null check inside the target.
internal fun IrValueParameter.slotType(bridge: IrClass? = null): IrType {
    if (bridge != null && kind == IrParameterKind.DispatchReceiver) return bridge.symbol.starProjectedType
    val erased = type.eraseTypeParameters()
    // Java enhancement can expose Integer as Int, but calls must still accept
    // null and reject numeric widening for this reference slot.
    if (erased.isPrimitiveType() && parent is IrFunction && (parent as IrFunction).isFromJava() &&
        (type.classifierOrNull?.owner is IrTypeParameter ||
            type.annotations.any { it.classSymbol.owner.classId == StandardClassIds.Annotations.EnhancedNullability }))
        return erased.makeNullable()
    if (erased.isPrimitiveType() && (type as? IrSimpleType)?.nullability == SimpleTypeNullability.DEFINITELY_NOT_NULL) {
        val parameter = type.classifierOrNull?.owner as? IrTypeParameter
        if (parameter != null) return parameter.defaultType.eraseTypeParameters()
    }
    return erased
}

/** Substitution changes the Kotlin signature of a fake override without adding a JVM method. */
internal fun IrFunction.differentErasure(visible: IrFunction, index: Int): IrType? {
    if (this == visible) return null
    val parameter = visible.parameters[index]
    val expected = if (parameter.kind == IrParameterKind.DispatchReceiver && visible.isFakeOverride)
        visible.parentAsClass.symbol.starProjectedType else parameter.slotType()
    val actual = parameters[index].slotType()
    // Both Java enhancement and substituting Int for T : Int? can hide a boxed JVM slot.
    if (actual.isNullablePrimitiveType() && (isFromJava() || expected.isPrimitiveType())) return actual
    // Arrays with the same Kotlin classifier can have different JVM component classes.
    if (actual.classOrNull == expected.classOrNull && (!actual.isReferenceArray() || actual == expected)) return null
    return actual.takeIf { it.classOrNull != null }
}

internal fun IrType.unboxesValue(): Boolean {
    val wrapper = classOrNull?.owner ?: return false
    if (!wrapper.isValue) return false
    if (InlineClassAbi.unboxType(this) != null) return true
    // Full checks the immediate underlying type. A non-null nested value class
    // still requires a wrapper check when the JVM keeps the outer value boxed.
    val field = wrapper.valueClassRepresentation?.underlyingPropertyNamesToTypes?.singleOrNull()?.second
    return field?.classOrNull?.owner?.isValue == true && !field.isMarkedNullable()
}

internal fun IrValueParameter.modifierBits(): Int {
    var bits = kind.indexRole.bits
    if (hasDefaultValue()) {
        bits = bits or PARAMETER_OPTIONAL
        if (type.classOrNull?.owner?.isValue == true) bits = bits or PARAMETER_INLINE_DEFAULT
        if (defaultValue == null && (parent as? IrSimpleFunction)?.isFakeOverride == false) {
            bits = bits or PARAMETER_OVERRIDE_DEFAULT
        }
    }
    if (varargElementType != null) bits = bits or PARAMETER_VARARG
    if (isObjectReceiver()) bits = bits or PARAMETER_OBJECT_RECEIVER
    if (type.hasTypeMarkers()) bits = bits or PARAMETER_MARKED_TYPE
    // Full selects its value-class adapter from the substituted signature, even for an erased T.
    if (type.unboxesValue()) bits = bits or PARAMETER_UNBOXES_VALUE
    return bits
}
