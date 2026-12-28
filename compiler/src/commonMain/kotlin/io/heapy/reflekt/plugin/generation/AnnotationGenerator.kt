package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.IndexScope
import io.heapy.reflekt.plugin.analysis.annotationConstructor
import io.heapy.reflekt.plugin.analysis.argument
import io.heapy.reflekt.plugin.analysis.needsInitialization
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.IrTransformer
import org.jetbrains.kotlin.name.Name

/** Explicit and default annotation arguments can both construct annotations, including inside arrays. */
internal class AnnotationGenerator(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    private val index: IndexScope,
    private val parent: IrDeclarationParent,
    private val callSite: IrCall?,
) : IrTransformer<IrBuilderWithScope>() {
    // A declaration's source offsets point into an unrelated file at a literal query site.
    override fun visitExpression(expression: IrExpression, data: IrBuilderWithScope): IrExpression {
        // A provider has no source call. Keep its synthetic offsets even in a clean build
        // where the declaration's default still carries locations from another Kotlin file.
        expression.startOffset = callSite?.startOffset ?: data.startOffset
        expression.endOffset = callSite?.endOffset ?: data.endOffset
        if (expression is IrConstructorCall) {
            val type = expression.type.classOrNull?.owner
            if (type?.kind == ClassKind.ANNOTATION_CLASS) {
                // The generated file embeds this default even if only an outer declaration named its type.
                (parent as? IrDeclaration)?.fileOrNull?.let { plugin.recordLookup(type, it) }
                type.annotationConstructor()?.let { return instance(data, it, expression) }
            }
        }
        return super.visitExpression(expression, data)
    }

    // K2 can reload a local annotation from the current module's binary directory during IC.
    // These uses are invalidated with their defaults. A frozen consumer needs the library's value.
    private fun requiresLookup(ctor: IrConstructor, call: IrConstructorCall) =
        !index.inCurrentModule(ctor.parentAsClass) && ctor.parameters.any { call.argument(it) == null && it.hasDefaultValue() }

    private val firstUse = mutableMapOf<IrValueParameter, IrContainerExpression>()
    private val helpers = mutableMapOf<IrValueParameter, IrSimpleFunction>()

    // Keep an ordinary default inline. A second use moves its code into a local function,
    // preserving fresh annotation instances without expanding a shared subtree twice.
    private fun IrBuilderWithScope.nestedArgument(parameter: IrValueParameter): IrExpression? {
        val expression = parameter.nestedDefault() ?: return null
        val first = firstUse[parameter]
        if (first == null) {
            val value = copyArgument(this, expression, parameter.type)
            return irBlock(resultType = parameter.type) { +value }.also { firstUse[parameter] = it }
        }
        val helper = helpers.getOrPut(parameter) {
            val method = localFunction("annotationDefault" + helpers.size, first.statements.single() as IrExpression)
            first.statements[0] = irCall(method)
            method
        }
        return irCall(helper)
    }

    private fun localFunction(label: String, value: IrExpression): IrSimpleFunction {
        val method = plugin.irFactory.buildFun {
            name = Name.identifier(label)
            returnType = value.type
            visibility = DescriptorVisibilities.LOCAL
            origin = IrDeclarationOrigin.LOCAL_FUNCTION
        }.apply { parent = this@AnnotationGenerator.parent }
        method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody {
            +irReturn(value.patchDeclarationParents(method))
        }
        return method
    }

    private fun finish(builder: IrBuilderWithScope, value: IrExpression): IrExpression {
        firstUse.clear()
        // K2's JVM inliner mistakes annotation implementations for anonymous classes
        // and rejects their extra default constructor in a downstream compilation.
        val isolate = callSite != null && generateSequence(parent) { (it as? IrDeclaration)?.parent }
            .any { it is IrSimpleFunction && it.isInline }
        if (!isolate && helpers.isEmpty()) return value
        return builder.irBlock(resultType = value.type) {
            helpers.values.forEach { +it }
            helpers.clear()
            if (isolate) {
                val method = localFunction("annotationValue", value)
                +method
                +irCall(method)
            } else +value
        }
    }

    fun declaredDefault(builder: IrBuilderWithScope, parameter: IrValueParameter): IrExpression = with(builder) {
        val owner = (parameter.parent as IrConstructor).parentAsClass
        if (index.annotationAccess(owner.file).canRead(parameter)) {
            val value = requireNotNull(parameter.defaultValue).expression
            return finish(builder, copyArgument(builder, value, parameter.type))
        }
        // A live default can become unreadable after a library replacement. Only removal returns null.
        val adapter = irCall(symbols.helper("fallback")).apply { arguments[0] = ownerToken(owner) }
        val value = irCall(symbols.method(adapter.type.classOrFail.owner, "annotationDefault")).apply {
            arguments[0] = adapter
            arguments[1] = ownerToken(owner)
            arguments[2] = irString(parameter.name.asString())
        }
        irAs(value, parameter.type)
    }

    private fun copyArgument(builder: IrBuilderWithScope, value: IrExpression, target: IrType): IrExpression {
        val copy = value.deepCopyWithSymbols(parent)
        // K2 reloads array defaults from a binary annotation as Array<out Any>.
        if (copy is IrVararg && target.isArray()) {
            copy.type = target
            copy.varargElementType = requireNotNull((target as IrSimpleType).arguments.single().typeOrNull)
        }
        return copy.transform(this, builder)
    }

    private fun IrValueParameter.nestedDefault(): IrExpression? {
        val element = if (type.isArray()) (type as IrSimpleType).arguments.single().typeOrNull else type
        if (element?.classOrNull?.owner?.kind != ClassKind.ANNOTATION_CLASS || defaultValue == null) return null
        return symbols.binaryDefault(plugin, this)
    }

    private fun IrBuilderWithScope.read(reader: IrVariable, parameter: IrValueParameter): IrExpression {
        val invoke = symbols.method(context.irBuiltIns.functionN(1), "invoke")
        return irCall(invoke.symbol, context.irBuiltIns.anyNType).apply {
            arguments[0] = irImplicitCast(irGet(reader), reader.type.makeNotNull())
            arguments[1] = irString(parameter.name.asString())
        }
    }

    private fun IrBuilderWithScope.fallback(parameter: IrValueParameter): IrExpression =
        plugin.defaultReader(symbols, (parameter.parent as IrConstructor).parentAsClass, parameter)?.let { irCall(it) }
            ?: nestedArgument(parameter)
            ?: copyArgument(this, symbols.binaryDefault(plugin, parameter), parameter.type)

    // JVM annotations resolve declaration defaults even for an explicitly supplied empty array.
    // If the default was removed after the caller was compiled, the explicit value remains valid.
    private fun IrBuilderWithScope.initialize(reader: IrVariable?, parameter: IrValueParameter): IrExpression {
        val fallback = if (parameter.defaultValue == null) irUnit() else fallback(parameter)
        return if (reader == null) fallback else irIfNull(context.irBuiltIns.unitType, irGet(reader),
            irBlock { +fallback; +irUnit() }, irBlock { +read(reader, parameter); +irUnit() })
    }

    fun materialize(
        builder: IrBuilderWithScope, ctor: IrConstructor, annotation: IrConstructorCall,
    ): IrExpression = finish(builder, instance(builder, ctor, annotation))

    private fun instance(
        builder: IrBuilderWithScope, ctor: IrConstructor, annotation: IrConstructorCall,
    ): IrExpression = with(builder) {
        val type = ctor.parentAsClass
        val live = requiresLookup(ctor, annotation)
        val hidden = ctor.parameters.filter {
            annotation.argument(it)?.needsInitialization(it) == true
        }
        fun copy(position: Int): IrExpression? {
            val parameter = ctor.parameters[position]
            return annotation.argument(parameter)?.let { copyArgument(builder, it, parameter.type) }
        }
        // A K2 annotation implementation uses Kotlin value spelling even for scalar arguments.
        if (ctor.parameters.isEmpty() && type.parent !is IrClass) return irCallConstructor(ctor.symbol, emptyList())
        return irBlock(resultType = type.defaultType) {
            val reader = if (!live && hidden.isEmpty() || index.inCurrentModule(type)) null else irTemporary(
                irCall(symbols.helper("annotationDefaults")).apply { arguments[0] = ownerToken(type) }
            )
            for (parameter in hidden) +initialize(reader, parameter)
            val saved = ctor.parameters.indices.map { position -> copy(position)?.let { irTemporary(it) } }
            val values = ctor.parameters.mapIndexed { i, parameter ->
                val explicit = saved[i]
                when {
                    explicit != null -> irGet(explicit)
                    reader == null -> fallback(parameter)
                    else -> irIfNull(plugin.irBuiltIns.anyNType, irGet(reader),
                        irImplicitCast(fallback(parameter), plugin.irBuiltIns.anyNType), read(reader, parameter))
                }
            }
            +annotationInstance(plugin, symbols, parent, ctor, values)
        }
    }
}
