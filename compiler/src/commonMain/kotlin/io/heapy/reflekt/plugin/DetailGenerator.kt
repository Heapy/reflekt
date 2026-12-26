package io.heapy.reflekt.plugin

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrVarargImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/** Keep reflective operations in a separate lazy initializer for each indexed class. */
internal class DetailGenerator(
    private val plugin: IrPluginContext,
    private val details: IrClass,
) {
    private val builtins = plugin.irBuiltIns
    private val members = Members(plugin)
    private fun IrClass.method(name: String) = functions.single { it.name.asString() == name }
    private val put = details.method("put")
    private val add = details.method("add")
    private val parameter = details.method("parameter")
    private val inputs = (add.parameters.last().type as IrSimpleType).arguments.first().typeOrNull!!
    private val value = builtins.arrayClass.owner.method("get")
    private val omitted = runtimeFunction("isArgumentOmitted")
    private val typeOf = plugin.finderForBuiltins()
        .findFunctions(CallableId(FqName("kotlin.reflect"), Name.identifier("typeOf"))).single()

    fun property(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        members.property(builder, parent, target)

    fun topLevelProperty(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        builder.lambda(parent, details.defaultType, builtins.unitType) { initializer, sink ->
            emit(initializer, sink, requireNotNull(target.getter), target)
            target.setter?.let { emit(initializer, sink, it, target) }
        }

    fun topLevel(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrSimpleFunction) =
        builder.lambda(parent, details.defaultType, builtins.unitType) { initializer, sink -> emit(initializer, sink, target) }

    fun constructors(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass): IrExpression? {
        if (owner.kind != ClassKind.CLASS || owner.modality !in setOf(Modality.OPEN, Modality.FINAL) ||
            owner.isInner || owner.typeParameters.isNotEmpty()) return null
        return builder.lambda(parent, details.defaultType, builtins.unitType) { initializer, sink ->
            emitConstructors(initializer, sink, owner, null)
        }
    }

    private fun IrBlockBodyBuilder.store(sink: IrValueParameter, name: String, result: IrExpression) {
        +irCall(put).apply {
            arguments[0] = irGet(sink)
            arguments[1] = irString(name)
            arguments[2] = result
        }
    }

    private fun IrBlockBodyBuilder.emitConstructors(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?,
    ) {
        if (owner.primaryConstructor == null) store(sink, "primaryConstructor", irNull())
        var complete = true
        for (ctor in owner.constructors) {
            if (!supported(ctor) || !emit(initializer, sink, ctor, generic = generic)) complete = false
        }
        if (complete) store(sink, "completeConstructors", irBoolean(true))
    }

    fun generate(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass, separateConstructors: Boolean) =
        builder.lambda(parent, details.defaultType, builtins.unitType) { initializer, sink ->
            fun fact(name: String, result: IrExpression) = store(sink, name, result)
            val tokens = if (owner.typeParameters.isEmpty() || owner.isInner) null else GenericTokens(this, sink, owner)
            val generic = tokens?.takeIf { it.declare() }
            for (operation in listOf(
                "annotations", "superclasses", "allSuperclasses", "supertypes", "allSupertypes", "starProjectedType",
                "typeParameters", "nestedClasses", "sealedSubclasses", "companionObject",
            )) {
                members.lower(this, initializer, owner, null, operation, generic?.let { it::token })?.let { fact(operation, it) }
            }
            if (owner.modality != Modality.SEALED) fact("sealedSubclasses", emptyListExpression())
            val genericInner = owner.isInner && (owner.typeParameters.isNotEmpty() ||
                owner.parentClassOrNull?.let { it.typeParameters.isNotEmpty() || it.isInner } == true)
            if ((tokens != null && generic == null) || genericInner ||
                owner.kind !in setOf(ClassKind.CLASS, ClassKind.OBJECT, ClassKind.INTERFACE, ClassKind.ENUM_CLASS)) return@lambda
            if (owner.kind == ClassKind.CLASS && owner.modality in setOf(Modality.OPEN, Modality.FINAL)) {
                if (!separateConstructors) emitConstructors(initializer, sink, owner, generic)
            } else if (owner.kind != ClassKind.CLASS && owner.kind != ClassKind.ENUM_CLASS) {
                fact("primaryConstructor", irNull())
                fact("constructors", emptyListExpression())
            }
            var functionsComplete = true
            var propertiesComplete = true
            for (fn in owner.declarations.filterIsInstance<IrSimpleFunction>()) {
                if (fn.correspondingPropertySymbol != null || fn.parameters.firstOrNull()?.kind != IrParameterKind.DispatchReceiver) continue
                if (!supported(fn) || fn.typeParameters.any { it.isReified } ||
                    fn.parameters.any { it.kind == IrParameterKind.Context }) {
                    functionsComplete = false
                    continue
                }
                if (!emit(initializer, sink, fn, generic = generic)) functionsComplete = false
            }
            for (prop in owner.declarations.filterIsInstance<IrProperty>()) {
                val getter = prop.getter
                if (getter != null && getter.parameters.firstOrNull()?.kind != IrParameterKind.DispatchReceiver) continue
                if (getter == null || !supported(getter) ||
                    (prop.isDelegated && (prop.backingField == null || getter.parameters.size != 1)) ||
                    (getter.visibility != DescriptorVisibilities.PUBLIC && getter.parameters.size != 1) ||
                    getter.parameters.any { it.kind == IrParameterKind.Context } ||
                    prop.isVar && (prop.setter?.let(::supported) != true || getter.parameters.size != 1 && prop.setter?.visibility != DescriptorVisibilities.PUBLIC)) {
                    propertiesComplete = false
                    continue
                }
                if (!emit(initializer, sink, getter, prop, generic)) propertiesComplete = false
                prop.setter?.let { if (!emit(initializer, sink, it, prop, generic)) propertiesComplete = false }
            }
            if (functionsComplete) fact("completeFunctions", irBoolean(true))
            if (propertiesComplete) fact("completeProperties", irBoolean(true))
        }

    /** Build the parameters before their bounds so F-bounded and mutually recursive types can refer to them. */
    private inner class GenericTokens(
        private val body: IrBlockBodyBuilder, private val sink: IrValueParameter, private val owner: IrClass?,
        private val method: IrSimpleFunction? = null,
    ) {
        private fun reference(type: IrClass) = IrClassReferenceImpl(body.startOffset, body.endOffset,
            builtins.kClassClass.starProjectedType, type.symbol, type.symbol.starProjectedType)

        private fun invoke(name: String, vararg args: IrExpression) = body.irCall(details.method(name)).apply {
            arguments[0] = body.irGet(sink)
            args.forEachIndexed { index, arg -> arguments[index + 1] = arg }
        }

        private fun array(name: String, elements: List<IrExpression>) =
            body.irVararg(requireNotNull(details.method(name).parameters.last().varargElementType), elements)

        private fun variance(value: org.jetbrains.kotlin.types.Variance) =
            body.irString(value.name.removeSuffix("_VARIANCE"))

        fun declare(function: IrVariable? = null): Boolean = with(body) {
            val parameters = method?.typeParameters ?: requireNotNull(owner).typeParameters
            val offset = if (method == null) 0 else owner?.typeParameters?.size ?: 0
            val bounds = parameters.map { p -> p.superTypes.map { token(it) ?: return false } }
            for (p in parameters) {
                val container = if (function == null) reference(requireNotNull(owner)) else irGet(function)
                +invoke("declare", container, irString(p.name.asString()), variance(p.variance))
            }
            bounds.forEachIndexed { i, types -> +invoke("bounds", irInt(offset + i), array("bounds", types)) }
            true
        }

        fun token(type: IrType): IrExpression? = with(body) {
            val simple = type as? IrSimpleType ?: return null
            val nullable = irBoolean(simple.isMarkedNullable())
            when (val classifier = simple.classifier.owner) {
                is IrTypeParameter -> {
                    val index = when (classifier.parent) {
                        owner -> classifier.index
                        method -> (owner?.typeParameters?.size ?: 0) + classifier.index
                        else -> return null
                    }
                    invoke("parameterType", irInt(index), nullable)
                }
                is IrClass -> {
                    val projections = simple.arguments.map { arg ->
                        if (arg is IrTypeProjection) invoke("projection", variance(arg.variance), token(arg.type) ?: return null)
                        else invoke("projection", irString(""), irNull())
                    }
                    invoke("classType", reference(classifier), nullable, array("classType", projections))
                }
                else -> null
            }
        }
    }

    private fun IrBuilderWithScope.emptyListExpression() = irCall(plugin.finderForBuiltins().findFunctions(
        CallableId(FqName("kotlin.collections"), Name.identifier("emptyList"))).single(), builtins.listClass.typeWith(builtins.anyType)).apply {
        typeArguments[0] = builtins.anyType
    }

    private fun supported(target: IrFunction) =
        target.visibility in setOf(DescriptorVisibilities.PUBLIC, DescriptorVisibilities.INTERNAL,
            DescriptorVisibilities.PROTECTED, DescriptorVisibilities.PRIVATE) &&
            (target.visibility == DescriptorVisibilities.PUBLIC || !target.isFakeOverride)

    private fun IrBlockBodyBuilder.emit(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty? = null,
        generic: GenericTokens? = null,
    ): Boolean {
        val flags = buildList {
            add(target.visibility.name.uppercase())
            if (target is IrConstructor) {
                add("constructor")
                if (target.isPrimary) add("primary")
            }
            if (target is IrSimpleFunction) {
                add(target.modality.name)
                if (!target.isFakeOverride) add("declared")
                if (target.isOperator) add("operator")
                if (target.isInfix) add("infix")
                if (target.isExternal) add("external")
            } else add("FINAL")
            if (target.isInline) add("inline")
            if (property?.isLateinit == true) add("lateinit")
            if (property?.isConst == true) add("const")
            if (property?.setter == target) add("setter")
            if (target.parameters.any { it.kind == IrParameterKind.ExtensionReceiver }) add("extension")
        }
        val inheritedAny = target is IrSimpleFunction && target.isFakeOverride &&
            target.overriddenSymbols.singleOrNull()?.owner?.parentClassOrNull?.symbol == builtins.anyClass &&
            target.name.asString() in setOf("equals", "hashCode", "toString") && target.annotations.isEmpty()
        val reference = when {
            inheritedAny -> null
            property == null -> callable(plugin, parent, target)
            else -> members.property(this, parent, property) ?: return false
        }
        val functionType = builtins.functionN(target.parameters.size)
            .typeWith(target.parameters.map { parameter ->
                if (parameter.kind == IrParameterKind.DispatchReceiver && target.isFakeOverride)
                    target.parentAsClass.defaultType else parameter.type
            } + target.returnType)
        val function = if (target is IrSimpleFunction && target.typeParameters.isNotEmpty())
            irTemporary(requireNotNull(reference)) else null
        val tokens = if (function == null) generic else GenericTokens(this, sink, target.parentClassOrNull, target as IrSimpleFunction)
        val signature = if (tokens == null) irCall(typeOf).apply { typeArguments[0] = functionType }
            else tokens.token(functionType) ?: return false
        if (function != null && tokens?.declare(function) != true) return false
        if (inheritedAny) {
            +irCall(details.method("addAnyMethod")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = irString(target.name.asString())
                arguments[2] = signature
                arguments[3] = irString(flags.joinToString(" "))
            }
        } else {
            val annotations = members.annotations(this, parent, property ?: target)
            val invoke = invoker(parent, target)
            +irCall(if (target.isSuspend) details.method("addSuspend") else add).apply {
                arguments[0] = irGet(sink)
                arguments[1] = if (function == null) requireNotNull(reference) else irGet(function)
                arguments[2] = signature
                arguments[3] = irString(flags.joinToString(" "))
                arguments[4] = annotations ?: irNull()
                arguments[5] = invoke
            }
        }
        for (p in target.parameters) {
            val kind = when (p.kind) {
                IrParameterKind.DispatchReceiver -> "INSTANCE"
                IrParameterKind.ExtensionReceiver -> "EXTENSION_RECEIVER"
                else -> "VALUE"
            }
            val metadata = members.annotations(this, parent, p)
            +irCall(parameter).apply {
                arguments[0] = irGet(sink)
                arguments[1] = if (kind == "VALUE" && !p.name.isSpecial) irString(p.name.asString()) else irNull()
                arguments[2] = irString(kind)
                arguments[3] = irBoolean(p.hasDefaultValue())
                arguments[4] = irBoolean(p.varargElementType != null)
                arguments[5] = metadata ?: irNull()
            }
        }
        if (property?.isDelegated == true && property.getter == target) {
            val field = requireNotNull(property.backingField)
            val read = lambda(parent, inputs, builtins.anyNType) { _, args ->
                val receiver = irCall(value.symbol, builtins.anyNType).apply {
                    arguments[0] = irGet(args)
                    arguments[1] = irInt(0)
                }
                +irReturn(irGetField(irAs(receiver, target.parentAsClass.symbol.starProjectedType), field,
                    field.type.eraseTypeParameters()))
            }
            +irCall(details.method("delegate")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = read
            }
        }
        return true
    }

    private fun runtimeFunction(name: String) =
        plugin.finderForBuiltins().findFunctions(
            CallableId(FqName("io.heapy.reflekt"), Name.identifier(name))
        ).single()

    private val inherited by lazy { runtimeFunction("callInherited") }
    private val inheritedSuspend by lazy { runtimeFunction("callInheritedSuspend") }

    private fun defaultOwner(target: IrSimpleFunction): IrSimpleFunction? {
        if (target.parameters.any { it.defaultValue != null } && !target.isFakeOverride) return target
        return target.overriddenSymbols.firstNotNullOfOrNull { defaultOwner(it.owner) }
    }

    private fun IrBuilderWithScope.invoker(parent: IrSimpleFunction, target: IrFunction) =
        lambda(parent, inputs, builtins.anyNType, target.isSuspend) { wrapper, args ->
            if (target is IrSimpleFunction && target.parameters.any { it.hasDefaultValue() }) {
                val base = defaultOwner(target)
                if (base != null && base != target) {
                    val reference = callable(plugin, wrapper, base)
                    +irReturn(irCall(if (target.isSuspend) inheritedSuspend else inherited).apply {
                        arguments[0] = reference
                        arguments[1] = irGet(args)
                    })
                    return@lambda
                }
            }
            val locals = mutableMapOf<IrValueDeclaration, IrVariable>()
            for ((i, p) in target.parameters.withIndex()) {
                fun read(fn: IrSimpleFunctionSymbol, type: IrType) = irCall(fn, type).apply {
                    arguments[0] = irGet(args)
                    arguments[1] = irInt(i)
                }
                val erased = p.type.eraseTypeParameters()
                val supplied = irAs(read(value.symbol, builtins.anyNType), erased)
                // Default expressions may read the receiver and earlier arguments. Evaluate them once, in order.
                val default = p.defaultValue?.expression?.deepCopyWithSymbols(wrapper)?.transform(
                    object : IrElementTransformerVoid() {
                        override fun visitGetValue(expression: IrGetValue): IrExpression =
                            locals[expression.symbol.owner]?.let { irGet(it) } ?: expression
                    }, null
                ) ?: p.varargElementType?.let { IrVarargImpl(startOffset, endOffset, erased, it.eraseTypeParameters(), emptyList()) }
                if (target.typeParameters.isNotEmpty() || target.parentClassOrNull?.typeParameters?.isNotEmpty() == true) {
                    default?.remapTypes(object : AbstractTypeRemapper() {
                        override fun remapTypeOrNull(type: IrType) = type.eraseTypeParameters()
                    })
                }
                val argument = if (default == null) supplied
                    else irIfThenElse(erased, read(omitted, builtins.booleanType), default, supplied)
                locals[p] = irTemporary(argument)
            }
            +irReturn(adapterCall(target).apply {
                target.parameters.forEachIndexed { index, p -> arguments[index] = irGet(locals.getValue(p)) }
            })
        }

    private fun IrBuilderWithScope.lambda(
        parent: IrSimpleFunction, input: IrType, output: IrType, suspending: Boolean = false,
        generate: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter) -> Unit,
    ): IrExpression {
        val fn = plugin.irFactory.buildFun {
            name = Name.special("<anonymous>")
            isSuspend = suspending
            returnType = output
            visibility = DescriptorVisibilities.LOCAL
            origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
        }.apply {
            this.parent = parent
            val parameter = addValueParameter("input", input)
            body = DeclarationIrBuilder(plugin, symbol).irBlockBody { generate(this@apply, parameter) }
        }
        return IrFunctionExpressionImpl(startOffset, endOffset, (if (suspending) builtins.suspendFunctionN(1) else builtins.functionN(1)).typeWith(input, output),
            fn, IrStatementOrigin.LAMBDA)
    }
}
