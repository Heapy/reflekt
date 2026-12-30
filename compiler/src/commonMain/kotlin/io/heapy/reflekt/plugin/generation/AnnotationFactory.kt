package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.ANNOTATION_FACTORY_KEY
import io.heapy.reflekt.plugin.analysis.hasAnnotationFactory
import io.heapy.reflekt.plugin.symbols.AnnotationFactory
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

private const val PREFIX = "ReflektAnnotationFactory"

// The declaring library owns the implementation of its current annotation interface. A frozen client
// supplies explicit arguments by name and delegates unknown elements to the installed default reader.
internal fun IrPluginContext.annotationFactory(symbols: CompilerSymbols, ctor: IrConstructor): AnnotationFactory? {
    val type = ctor.parentAsClass
    val file = type.fileOrNull
    if (file == null && !hasAnnotationFactory(type)) return null
    return symbols.annotationFactories.getOrPut(type) {
        val holder = if (file == null) annotationHolder(type, PREFIX)
        else annotationClass(this, symbols, ctor, file).apply {
            name = annotationHolderName(type, PREFIX)
            visibility = DescriptorVisibilities.PUBLIC
        }
        val default = reader(holder, "defaultFor", irBuiltIns.anyNType)
        default.addValueParameter("name", irBuiltIns.stringType)
        val factory = reader(holder, "create", type.defaultType)
        val lookup = factory.addValueParameter("read", irBuiltIns.functionN(1).typeWith(irBuiltIns.stringType, irBuiltIns.anyNType))
        if (file != null) {
            metadataDeclarationRegistrar.addCustomMetadataExtension(type, ANNOTATION_FACTORY_KEY, byteArrayOf(1))
            factory.body = DeclarationIrBuilder(this, factory.symbol).irBlockBody {
                val values = ctor.parameters.map { readElement(symbols, lookup, irString(it.name.asString())) }
                +irReturn(annotationInstance(this@annotationFactory, symbols, factory, ctor, values))
            }
        }
        AnnotationFactory(factory, default)
    }
}

internal fun IrBuilderWithScope.readElement(
    symbols: CompilerSymbols, reader: IrValueDeclaration, name: IrExpression,
): IrExpression {
    val invoke = symbols.method(context.irBuiltIns.functionN(1), "invoke")
    return irCall(invoke.symbol, context.irBuiltIns.anyNType).apply {
        arguments[0] = irImplicitCast(irGet(reader), reader.type.makeNotNull())
        arguments[1] = name
    }
}

internal fun IrBuilderWithScope.elementReader(
    plugin: IrPluginContext, symbols: CompilerSymbols, parent: IrDeclarationParent,
    ctor: IrConstructor, saved: List<IrVariable?>, defaults: IrVariable?, factory: AnnotationFactory,
): IrExpression {
    if (defaults != null && saved.all { it == null }) return irImplicitCast(irGet(defaults), defaults.type.makeNotNull())
    val builtins = plugin.irBuiltIns
    return lambda(plugin, parent, builtins.stringType, builtins.anyNType) { _, name ->
        for ((i, value) in saved.withIndex()) {
            if (value == null) continue
            val key = irString(ctor.parameters[i].name.asString())
            +irIfThen(builtins.unitType, irEquals(irGet(name), key),
                irReturn(irImplicitCast(irGet(value), builtins.anyNType)))
        }
        // An explicit-only client does not query the index. A replacement may add an element.
        +irReturn(if (defaults == null) irCall(factory.default).apply { arguments[0] = irGet(name) }
            else readElement(symbols, defaults, irGet(name)))
    }
}
