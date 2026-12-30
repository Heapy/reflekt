package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.model.*
import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.*
import io.heapy.reflekt.plugin.optimization.hasPlainSignature
import io.heapy.reflekt.plugin.optimization.hasStandardAnyParameters
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal expect val internalEnumEntriesGetter: Boolean

internal class CallableMetadataGenerator(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    private val members: MemberGenerator,
    disabled: Set<Optimization>, private val shared: SharedReferenceGenerator?,
) {
    private val builtins = plugin.irBuiltIns
    private val directInvocation = Optimization.DIRECT_INVOCATION !in disabled
    private val compact = Optimization.COMPACT_METADATA !in disabled
    private val inputs = symbols.argumentSlots
    private val value = symbols.arrayGet
    private val invokers = InvokerGenerator(plugin, symbols, inputs)
    private val typeOf = symbols.typeOf

    private fun IrBlockBodyBuilder.emitPlain(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, reference: IrExpression,
        flags: Int, defaults: DefaultArguments, kind: InvokerKind, sharedReader: Boolean,
    ) {
        fun token(type: IrType?) = if (type == null) irNull() else irCall(typeOf).apply { typeArguments[0] = type }
        // FunctionN.invoke is a reflection boundary. The argument binder needs the raw target.
        val invoke = if (sharedReader) null else invokers.generate(this, parent, target, defaults, kind)
        +irCall(symbols.metadataMethod(sink, if (sharedReader) "addShared" else "addPlain")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = reference
            arguments[2] = irInt(flags)
            arguments[3] = token(target.returnType)
            arguments[4] = token(target.parameters.getOrNull(0)?.type)
            arguments[5] = token(target.parameters.getOrNull(1)?.type)
            if (invoke != null) arguments[6] = invoke
        }
        emitParameters(parent, sink, target, defaults, plain = true)
    }

    private fun IrBlockBodyBuilder.emitParameters(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, defaults: DefaultArguments, plain: Boolean,
    ) {
        val direct = target.invocationTarget()
        val bridge = symbols.dispatchBridge(plugin, target, direct)
        val owner = when (defaults) {
            DefaultArguments.Local -> direct
            is DefaultArguments.KotlinDispatch -> defaults.declaration
            is DefaultArguments.Inherited -> defaults.declaration
        }
        if (target.implicitDispatchReceiver != null) {
            +irCall(symbols.metadataMethod(sink, "plainParameter")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = irNull()
                arguments[2] = irInt(PARAMETER_INSTANCE or PARAMETER_OBJECT_RECEIVER)
            }
        }
        val parameters = target.parameters
        registrationBatches(plugin, parent, sink, "parameters", parameters.size, endOf = { parameters.batchEnd(it) }) {
                part, input, start, end ->
            for (index in start until end) {
                val forwarding = bridge?.takeIf { parameters[index].kind == IrParameterKind.DispatchReceiver }
                val actual = forwarding?.symbol?.starProjectedType ?: direct.differentErasure(target, index)
                // The interface default stub still accepts any instance of that interface.
                val omitted = if (owner == direct && (forwarding == null || defaults == DefaultArguments.Local))
                    actual else owner.differentErasure(target, index)
                emitParameter(part, input, parameters[index], plain, actual, omitted)
            }
        }
    }

    private fun IrBlockBodyBuilder.emitParameter(
        parent: IrSimpleFunction, sink: IrValueParameter, p: IrValueParameter, plain: Boolean,
        actual: IrType?, omitted: IrType?,
    ) {
        val any = actual?.classOrNull == builtins.anyClass && omitted == actual
        val erased = !any && (actual != null || omitted != null)
        val method = symbols.metadataMethod(sink, parameterMethod(erased, plain))
        val annotations = if (erased || !plain)
            members.memberAnnotations(this, parent, sink, p.parent as IrFunction, p.annotationDeclaration()) else null
        +irCall(method).apply {
            arguments[0] = irGet(sink)
            arguments[1] = parameterName(p)
            arguments[2] = irInt(p.modifierBits() or if (any) PARAMETER_ANY_ERASURE else 0)
            if (erased || !plain) arguments[3] = annotations ?: irNull()
            if (erased) {
                arguments[4] = actual?.let { classToken(it) } ?: irNull()
                arguments[5] = omitted?.let { classToken(it) } ?: irNull()
            }
        }
    }

    private fun parameterMethod(erased: Boolean, plain: Boolean) = when {
        erased -> "erasedParameter"
        plain -> "plainParameter"
        else -> "parameter"
    }

    private fun IrBuilderWithScope.parameterName(p: IrValueParameter) =
        p.indexName?.let { irString(it) } ?: irNull()

    // K2 copies the first declaration's flags into a fake override. Other parents
    // can supply independent modifiers. Visit each node in a diamond once.
    private val inheritedFlags = mutableMapOf<IrSimpleFunction, Int>()

    private fun IrSimpleFunction.intersectionFlags(): Int {
        if (!isFakeOverride) return functionFlags()
        return inheritedFlags.getOrPut(this) {
            var bits = 0
            for (parent in overriddenSymbols) bits = bits or parent.owner.intersectionFlags()
            bits and intersectionMask(lookupJvmMethodAnnotations)
        }
    }

    private fun IrFunction.registrationFlags(
        property: IrProperty?, defaults: DefaultArguments, inheritedEnum: Boolean,
    ): Int {
        if (inheritedEnum) return FUNCTION_PROTECTED or FUNCTION_FINAL
        // A class method supplies modality in Full 2.5. Properties and inherited
        // interface defaults keep the Kotlin declaration's modality.
        val fake = (this as? IrSimpleFunction)?.takeIf { lookupJvmMethodAnnotations && it.isFakeOverride }
        val inherited = fake?.inheritedDeclaration()
        val implementation = fake?.classImplementation()
        var flags = modifierBits(property, if (property != null || implementation == null) inherited else null)
        if (property == null && this is IrSimpleFunction && isFakeOverride)
            flags = flags or intersectionFlags()
        if (implementation != null && inherited?.usesBridge(implementation) == true)
            flags = flags or FUNCTION_INHERITED_BRIDGE
        if (internalEnumEntriesGetter && property?.getter == this &&
            dispatchReceiverParameter == null && parentClassOrNull?.isEnumClass == true) {
            flags = flags or FUNCTION_INTERNAL_GETTER
        }
        if (defaults is DefaultArguments.Inherited) flags = flags or FUNCTION_DELEGATED_DEFAULTS
        return flags
    }

    fun generate(
        body: IrBlockBodyBuilder, parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction,
        property: IrProperty?, generic: GenericTokens?,
    ): Boolean = with(body) {
        val defaults = target.analyzeDefaults()
        val inheritedEnum = target.isInheritedEnumMethod()
        val base = target.registrationFlags(property, defaults, inheritedEnum) or members.callerFlags(parent, target)
        val anyOwner = target.anyMethodOwner()
        val inheritedAny = anyOwner?.symbol == builtins.anyClass && target.annotations.isEmpty()
        if (inheritedAny && emitAnyMethod(target, sink, generic, base)) return true
        val inherited = inheritedAny || inheritedEnum
        val typed = if (inherited) null else shared?.emit(this, parent, target, property)
        val reference = if (inherited) null else typed ?: reference(parent, target, property) ?: return false
        val kind = if (directInvocation && property == null) invokers.kind(target, defaults, typed != null) else InvokerKind.ARRAY
        val flags = when (kind) {
            InvokerKind.ARRAY -> base
            InvokerKind.CHECKED -> base or FUNCTION_CHECKED_BODY
            InvokerKind.PAIR -> base or FUNCTION_PAIR_BODY
        }
        val tokens = signatureTokens(sink, target, flags, generic)
        if (reference != null && target.compactSignature(tokens, property)) {
            emitPlain(parent, sink, target, reference, flags, defaults, kind, sharedReader = typed != null && property != null)
            return true
        }
        emitFull(parent, sink, target, property, tokens, reference, flags, defaults, kind)
    }

    private fun IrBlockBodyBuilder.signatureTokens(
        sink: IrValueParameter, target: IrFunction, flags: Int, generic: GenericTokens?,
    ): GenericTokens? {
        if (generic != null || target is IrSimpleFunction && target.typeParameters.isNotEmpty()) return generic
        val flexible = target is IrSimpleFunction && target.isFakeOverride &&
            (target.returnType.containsFlexibleArray() || target.parameters.any { it.type.containsFlexibleArray() })
        val optional = target.parent is IrClass && (target.returnType.hasOptionalClassifier(sink.parent) ||
            target.parameters.any { it.type.hasOptionalClassifier(sink.parent) })
        if (!optional && !flexible && flags and FUNCTION_MARKED_RETURN == 0 && target.parameters.none { it.type.hasTypeMarkers() }) return null
        return GenericTokens(symbols, this, sink, target.parentClassOrNull)
    }

    private fun IrFunction.compactSignature(generic: GenericTokens?, property: IrProperty?) =
        compact && generic == null && hasPlainSignature(property)

    private fun IrBlockBodyBuilder.emitAnyMethod(
        target: IrFunction, sink: IrValueParameter, generic: GenericTokens?, flags: Int,
    ): Boolean {
        if (!compact || generic != null || target.parentAsClass.isInner || !target.hasStandardAnyParameters()) return false
        +irCall(symbols.metadataMethod(sink, "addAnyMethod")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = ownerToken(target.parentAsClass)
            arguments[2] = irString(target.name.asString())
            arguments[3] = irInt(flags)
        }
        return true
    }

    private fun IrFunction.anyMethodOwner(): IrClass? =
        if (this is IrSimpleFunction && overridesAny()) invocationTarget().parentClassOrNull else null

    private fun IrSimpleFunction.overridesAny(): Boolean = when (name.asString()) {
        "equals", "hashCode", "toString" ->
            overriddenSymbols.any { it.owner.parentClassOrNull?.symbol == builtins.anyClass || it.owner.overridesAny() }
        else -> false
    }

    private fun IrBuilderWithScope.reference(
        parent: IrSimpleFunction, target: IrFunction, property: IrProperty?,
    ): IrExpression? {
        if (property != null) return members.property(this, parent, property)
        // The DSL can return a typed factory even for a constructor wider than Function22.
        // Restricted references are keys for access-controlled handles only.
        val exposed = target.exposedAsFunction() || target is IrConstructor && target.visibility == PUBLIC
        val direct = if (exposed) invokers.projected(target.invocationTarget()) else null
        return callable(plugin, parent, target, symbols, direct)
    }

    private fun IrBlockBodyBuilder.emitFull(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty?,
        generic: GenericTokens?, reference: IrExpression?, flags: Int, defaults: DefaultArguments, kind: InvokerKind,
    ): Boolean {
        val parameters = target.reflectionParameters
        val inherited = target.inheritedSignature()
        val original = inherited?.declaration
        val declared = original?.reflectionParameters
        val functionType = builtins.functionN(parameters.size)
            .typeWith(parameters.mapIndexed { index, parameter ->
                if (parameter.kind == IrParameterKind.DispatchReceiver && target.isFakeOverride)
                    target.parentAsClass.defaultType else parameter.type.inheritedType(declared?.getOrNull(index)?.type, inherited)
            } + target.returnType.inheritedType(original?.returnType, inherited))
        val function = if (target is IrSimpleFunction && target.typeParameters.isNotEmpty())
            irTemporary(requireNotNull(reference)) else null
        val tokens = if (function == null) generic else GenericTokens(symbols, this, sink, target.parentClassOrNull, target as IrSimpleFunction)
        val signature = if (tokens == null) irCall(typeOf).apply { typeArguments[0] = functionType }
        else {
            val value = tokens.signatureToken(functionType, member = target.parent is IrClass) ?: return false
            if (target.signatureSize() > REGISTRATION_LIMIT) boundedPayload(plugin, parent, value) else value
        }
        if (function != null && tokens?.declare(function, inherited) != true) return false
        register(parent, sink, target, property, if (function == null) reference else irGet(function), signature, flags, defaults, kind)
        emitGetterAnnotations(parent, sink, target, property)
        emitParameters(parent, sink, target, defaults, plain = false)
        if (property?.isDelegated == true && property.getter == target) {
            emitDelegate(parent, sink, target, requireNotNull(property.backingField))
        }
        return true
    }

    private fun IrBlockBodyBuilder.emitGetterAnnotations(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty?,
    ) {
        if (property?.getter != target) return
        val source = target.annotationDeclaration()
        if (!source.hasBinaryAnnotations()) return
        val annotations = members.memberAnnotations(this, parent, sink, target, source)
        +irCall(symbols.metadataMethod(sink, "getterAnnotations")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = annotations ?: irNull()
        }
    }

    private fun IrBlockBodyBuilder.register(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty?,
        reference: IrExpression?, signature: IrExpression, flags: Int, defaults: DefaultArguments, kind: InvokerKind,
    ) {
        if (reference == null) {
            +irCall(symbols.links(parent).registerInherited).apply {
                arguments[0] = irGet(sink)
                arguments[1] = irString(target.name.asString())
                arguments[2] = signature
                arguments[3] = irInt(flags)
            }
        } else {
            val source = (if (property?.getter == target) property else target).annotationDeclaration()
            val annotations = members.memberAnnotations(this, parent, sink, target, source)
            val staticLookup = property?.isStaticObjectProperty() ?: (source.hasBinaryAnnotations() &&
                (lookupJvmMethodAnnotations && target.parent is IrFile ||
                    target.dispatchReceiverParameter?.isObjectReceiver() == true || target.implicitDispatchReceiver != null))
            val invoke = invokers.generate(this, parent, target, defaults, kind)
            +irCall(symbols.metadataMethod(sink, "add")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = reference
                arguments[2] = signature
                arguments[3] = irInt(if (staticLookup) flags or FUNCTION_CALL_ANNOTATIONS else flags)
                arguments[4] = annotations ?: irNull()
                arguments[5] = invoke
            }
            if (target is IrSimpleFunction && target.dispatchReceiverParameter != null && target != property?.setter) {
                emitAnnotationTypes(parent, sink, source)
            }
        }
    }

    private fun IrBlockBodyBuilder.emitAnnotationTypes(
        parent: IrSimpleFunction, sink: IrValueParameter, source: IrAnnotationContainer,
    ) {
        val annotations = source.annotations
        registrationBatches(plugin, parent, sink, "markers", annotations.size,
            endOf = { minOf(it + REGISTRATION_LIMIT, annotations.size) }) { part, input, start, end ->
            for (index in start until end) {
                val type = annotations[index].classSymbol.owner
                if (!type.isRuntimeAnnotation()) continue
                +irCall(symbols.metadataMethod(input, "annotationType")).apply {
                    arguments[0] = irGet(input)
                    val token = ownerToken(type)
                    arguments[1] = if (type.mayBeMissing(part))
                        members.optionalValue(this@registrationBatches, part, type, token, token.type) else token
                    arguments[2] = irString(type.annotationNames())
                }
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
        +irCall(symbols.metadataMethod(sink, "delegate")).apply {
            arguments[0] = irGet(sink)
            arguments[1] = read
        }
    }
}
