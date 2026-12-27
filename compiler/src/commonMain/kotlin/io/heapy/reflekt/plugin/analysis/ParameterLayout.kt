package io.heapy.reflekt.plugin.analysis

import io.heapy.reflekt.model.ParameterModifiers
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.FqName

/** A missing mapping prevents both specialization and publication of a partial signature. */
internal enum class ParameterRole(val bits: Int, val named: Boolean = false) {
    INSTANCE(ParameterModifiers.INSTANCE),
    EXTENSION(ParameterModifiers.EXTENSION),
    VALUE(ParameterModifiers.VALUE, named = true),
}

internal val IrParameterKind.indexRole: ParameterRole?
    get() = when (this) {
        IrParameterKind.DispatchReceiver -> ParameterRole.INSTANCE
        IrParameterKind.ExtensionReceiver -> ParameterRole.EXTENSION
        IrParameterKind.Regular -> ParameterRole.VALUE
        IrParameterKind.Context -> null
    }

internal fun IrFunction.hasIndexedParameters(): Boolean = parameters.all { it.kind.indexRole != null }

internal fun IrSimpleFunction.hasPropertyShape(): Boolean =
    parameters.size <= 2 && hasIndexedParameters() && typeParameters.none { it.isReified }

internal val IrValueParameter.indexName: String?
    get() = if (requireNotNull(kind.indexRole).named && !name.isSpecial) name.asString() else null

private val jvmStatic = FqName("kotlin.jvm.JvmStatic")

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
    var bits = requireNotNull(kind.indexRole).bits
    if (hasDefaultValue()) {
        bits = bits or ParameterModifiers.OPTIONAL
        if (defaultValue == null && (parent as? IrSimpleFunction)?.isFakeOverride == false) {
            bits = bits or ParameterModifiers.OVERRIDE_DEFAULT
        }
    }
    if (varargElementType != null) bits = bits or ParameterModifiers.VARARG
    if (isObjectReceiver()) bits = bits or ParameterModifiers.OBJECT_RECEIVER
    return bits
}
