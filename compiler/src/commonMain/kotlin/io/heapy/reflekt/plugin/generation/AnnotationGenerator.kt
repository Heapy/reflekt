package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.IndexScope
import io.heapy.reflekt.plugin.analysis.annotationConstructor
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.IrTransformer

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
        if (callSite != null) {
            expression.startOffset = callSite.startOffset
            expression.endOffset = callSite.endOffset
        }
        if (expression is IrConstructorCall) {
            val type = expression.type.classOrNull?.owner
            if (type?.kind == ClassKind.ANNOTATION_CLASS) {
                // The generated file embeds this default even if only an outer declaration named its type.
                (parent as? IrDeclaration)?.fileOrNull?.let { plugin.recordLookup(type, it) }
                type.annotationConstructor()?.let { return materialize(data, it, expression) }
            }
        }
        return super.visitExpression(expression, data)
    }

    // K2 stores top-level annotation arguments by name and nested constructor calls by position.
    private fun IrConstructorCall.argument(parameter: IrValueParameter): IrExpression? =
        if (this is IrAnnotation) argumentMapping[parameter.name] else arguments[parameter.indexInParameters]

    // K2 can reload a local annotation from the current module's binary directory during IC.
    // These uses are invalidated with their defaults. A frozen consumer needs the library's value.
    private fun requiresLookup(ctor: IrConstructor, call: IrConstructorCall) =
        !index.inCurrentModule(ctor.parentAsClass) && ctor.parameters.any { call.argument(it) == null && it.hasDefaultValue() }

    fun copyValue(builder: IrBuilderWithScope, value: IrExpression, target: IrType): IrExpression {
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
        return if (element?.classOrNull?.owner?.kind == ClassKind.ANNOTATION_CLASS) defaultValue?.expression else null
    }

    fun materialize(
        builder: IrBuilderWithScope, ctor: IrConstructor, annotation: IrConstructorCall,
    ): IrExpression = with(builder) {
        val live = requiresLookup(ctor, annotation)
        fun copy(parameter: IrValueParameter): IrExpression? {
            val value = annotation.argument(parameter) ?: if (live) null else parameter.nestedDefault()
            return value?.let { copyValue(builder, it, parameter.type) }
        }

        fun create(saved: List<IrVariable?>? = null, defaults: IrVariable? = null) = irCallConstructor(ctor.symbol, emptyList()).apply {
            ctor.parameters.forEachIndexed { index, parameter ->
                val explicit = if (saved == null) copy(parameter) else saved[index]?.let { irGet(it) }
                if (explicit != null) {
                    arguments[index] = explicit
                } else if (defaults != null && parameter.hasDefaultValue()) {
                    val invoke = symbols.method(context.irBuiltIns.functionN(1), "invoke")
                    arguments[index] = irAs(irCall(invoke.symbol, context.irBuiltIns.anyType).apply {
                        arguments[0] = irImplicitCast(irGet(defaults), defaults.type.makeNotNull())
                        arguments[1] = irString(parameter.name.asString())
                    }, parameter.type)
                }
            }
        }
        if (!live) return create()
        val type = ctor.parentAsClass
        return irBlock(resultType = type.defaultType) {
            val read = irTemporary(irCall(symbols.helper("annotationDefaults")).apply { arguments[0] = ownerToken(type) })
            // Both branches consume the same explicit values. Emitting them twice would double
            // the generated subtree at every nesting level that has an omitted default.
            val saved = ctor.parameters.map { parameter -> copy(parameter)?.let { irTemporary(it) } }
            +irIfNull(type.defaultType, irGet(read), create(saved), create(saved, read))
        }
    }
}
