package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.FunctionModifiers
import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.*
import io.heapy.reflekt.plugin.optimization.SharedReferences
import io.heapy.reflekt.plugin.optimization.hasPlainSignature
import io.heapy.reflekt.plugin.optimization.hasStandardAnyParameters
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal class CallableMetadataGenerator(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    private val members: MemberGenerator,
    disabled: Set<Optimization>,
) {
    private val builtins = plugin.irBuiltIns
    private val shared = if (Optimization.SHARED_REFERENCES in disabled) null else SharedReferences(plugin, symbols)
    private val compact = Optimization.COMPACT_METADATA !in disabled
    private val add = symbols.metadataMethod("add")
    private val parameter = symbols.metadataMethod("parameter")
    private val inputs = (add.parameters.last().type as IrSimpleType).arguments.first().typeOrNull!!
    private val value = symbols.arrayGet
    private val invokers = InvokerGenerator(plugin, symbols, inputs)
    private val typeOf = symbols.typeOf

    private fun IrBlockBodyBuilder.emitPlain(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, reference: IrExpression,
        flags: Int, defaults: DefaultArguments,
    ) {
        fun token(type: IrType?) = if (type == null) irNull() else irCall(typeOf).apply { typeArguments[0] = type }
        val invoke = invokers.generate(this, parent, target, defaults)
        +irCall(symbols.metadataMethod("addPlain")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = reference
            arguments[2] = irInt(flags)
            arguments[3] = token(target.returnType)
            arguments[4] = token(target.parameters.getOrNull(0)?.type)
            arguments[5] = token(target.parameters.getOrNull(1)?.type)
            arguments[6] = invoke
        }
        for (p in target.parameters) {
            +irCall(symbols.metadataMethod("plainParameter")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = parameterName(p)
                arguments[2] = irInt(p.modifierBits())
            }
        }
    }

    private fun IrBuilderWithScope.parameterName(p: IrValueParameter) =
        if (p.kind == IrParameterKind.Regular && !p.name.isSpecial) irString(p.name.asString()) else irNull()

    fun generate(
        body: IrBlockBodyBuilder, parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction,
        property: IrProperty?, generic: GenericTokens?,
    ): Boolean = with(body) {
        val defaults = target.analyzeDefaults()
        if (defaults == DefaultArguments.Unavailable) return false
        val inheritedEnum = target.isInheritedEnumMethod()
        val flags = if (inheritedEnum) FunctionModifiers.PROTECTED or FunctionModifiers.FINAL else target.modifierBits(property)
        val inheritedAny = target.inheritsAny()
        if (compact && generic == null && inheritedAny && !target.parentAsClass.isInner && target.hasStandardAnyParameters()) {
            +irCall(symbols.metadataMethod("addAnyMethod")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = ownerToken(target.parentAsClass)
                arguments[2] = irString(target.name.asString())
                arguments[3] = irInt(flags)
            }
            return true
        }
        val reference = if (inheritedAny || inheritedEnum) null else
            reference(parent, target, property) ?: return false
        if (compact && generic == null && reference != null && target.hasPlainSignature(property)) {
            emitPlain(parent, sink, target, reference, flags, defaults)
            return true
        }
        emitFull(parent, sink, target, property, generic, reference, flags, defaults)
    }

    private fun IrFunction.inheritsAny(): Boolean =
        this is IrSimpleFunction && isFakeOverride &&
            overriddenSymbols.singleOrNull()?.owner?.parentClassOrNull?.symbol == builtins.anyClass &&
            name.asString() in setOf("equals", "hashCode", "toString") && annotations.isEmpty()

    private fun IrBuilderWithScope.reference(
        parent: IrSimpleFunction, target: IrFunction, property: IrProperty?,
    ): IrExpression? = shared?.emit(this, parent, target, property)
        ?: if (property == null) callable(plugin, parent, target) else members.property(this, parent, property)

    private fun IrBlockBodyBuilder.emitFull(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty?,
        generic: GenericTokens?, reference: IrExpression?, flags: Int, defaults: DefaultArguments,
    ): Boolean {
        val functionType = builtins.functionN(target.parameters.size)
            .typeWith(target.parameters.map { parameter ->
                if (parameter.kind == IrParameterKind.DispatchReceiver && target.isFakeOverride)
                    target.parentAsClass.defaultType else parameter.type
            } + target.returnType)
        val function = if (target is IrSimpleFunction && target.typeParameters.isNotEmpty())
            irTemporary(requireNotNull(reference)) else null
        val tokens = if (function == null) generic else GenericTokens(symbols, this, sink, target.parentClassOrNull, target as IrSimpleFunction)
        val signature = if (tokens == null) irCall(typeOf).apply { typeArguments[0] = functionType }
            else tokens.token(functionType) ?: return false
        if (function != null && tokens?.declare(function) != true) return false
        register(parent, sink, target, property, if (function == null) reference else irGet(function), signature, flags, defaults)
        for (p in target.parameters) {
            val metadata = members.annotations(this, parent, p)
            +irCall(parameter).apply {
                arguments[0] = irGet(sink)
                arguments[1] = parameterName(p)
                arguments[2] = irInt(p.modifierBits())
                arguments[3] = metadata ?: irNull()
            }
        }
        if (property?.isDelegated == true && property.getter == target) {
            emitDelegate(parent, sink, target, requireNotNull(property.backingField))
        }
        return true
    }

    private fun IrBlockBodyBuilder.register(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty?,
        reference: IrExpression?, signature: IrExpression, flags: Int, defaults: DefaultArguments,
    ) {
        if (reference == null) {
            +irCall(symbols.metadataMethod("addInheritedMethod")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = irString(target.name.asString())
                arguments[2] = signature
                arguments[3] = irInt(flags)
            }
        } else {
            val annotations = members.annotations(this, parent, property ?: target)
            val invoke = invokers.generate(this, parent, target, defaults)
            +irCall(if (target.isSuspend) symbols.metadataMethod("addSuspend") else add).apply {
                arguments[0] = irGet(sink)
                arguments[1] = reference
                arguments[2] = signature
                arguments[3] = irInt(flags)
                arguments[4] = annotations ?: irNull()
                arguments[5] = invoke
            }
        }
    }

    private fun IrBlockBodyBuilder.emitDelegate(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, field: IrField,
    ) {
        val read = lambda(plugin, parent, inputs, builtins.anyNType) { _, args ->
            val receiver = irCall(value.symbol, builtins.anyNType).apply {
                arguments[0] = irGet(args)
                arguments[1] = irInt(0)
            }
            +irReturn(irGetField(irAs(receiver, target.parentAsClass.symbol.starProjectedType), field,
                field.type.eraseTypeParameters()))
        }
        +irCall(symbols.metadataMethod("delegate")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = read
        }
    }
}
