package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.analysis.ANNOTATION_FACTORY_KEY
import io.heapy.reflekt.plugin.analysis.containsEnumArray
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
        val prepare = reader(holder, "prepareDefaults", lookup.type)
        prepare.addValueParameter("read", lookup.type.makeNullable())
        AnnotationFactory(factory, default, prepare)
    }
}

// A replacement may add a default to a marker or to a previously required
// element. Only the producer knows which initializers must precede the client.
internal fun AnnotationFactory.prepareDefaults(
    plugin: IrPluginContext, symbols: CompilerSymbols, owner: IrClass, defaults: List<IrValueParameter>,
) {
    val builtins = plugin.irBuiltIns
    val observable = defaults.filter { it.type.containsEnumArray(inArray = true) }
    val method = prepare
    method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody {
        // Explicit-only callers skip the registry. A future declaration
        // can still add a default that their code does not mention.
        val registered = method.parameters.single()
        val direct = lambda(plugin, method, builtins.stringType, builtins.anyNType) { _, name ->
            +irReturn(irCall(default).apply { arguments[0] = irGet(name) })
        }
        val source = irTemporary(irIfNull(method.returnType, irGet(registered), direct,
            irImplicitCast(irGet(registered), method.returnType)))
        if (observable.isEmpty()) {
            +irReturn(irGet(source))
            return@irBlockBody
        }
        val only = observable.singleOrNull()
        fun IrBuilderWithScope.value(parameter: IrValueParameter) =
            readElement(symbols, source, irString(parameter.name.asString()))
        val saved = irTemporary(if (only != null) value(only)
            else orderedDefaults(plugin, symbols, method, owner, observable) { value(it) })
        +irReturn(lambda(plugin, method, builtins.stringType, builtins.anyNType) { _, name ->
            if (only != null) {
                +irIfThen(builtins.unitType, irEquals(irGet(name), irString(only.name.asString())), irReturn(irGet(saved)))
            } else {
                val hit = irTemporary(readElement(symbols, saved, irGet(name)))
                +irIfThen(builtins.unitType, irNotEquals(irGet(hit), irNull()), irReturn(irGet(hit)))
            }
            +irReturn(readElement(symbols, source, irGet(name)))
        })
    }
}

internal fun IrBuilderWithScope.orderedDefaults(
    plugin: IrPluginContext, symbols: CompilerSymbols, parent: IrDeclarationParent,
    type: IrClass, parameters: List<IrValueParameter>, value: IrBuilderWithScope.(IrValueParameter) -> IrExpression,
): IrExpression {
    val builtins = plugin.irBuiltIns
    val load = lambda(plugin, parent, builtins.stringType, builtins.anyNType) { fn, name ->
        for (parameter in parameters) {
            val key = irString(parameter.name.asString())
            val argument = value(parameter).patchDeclarationParents(fn)
            +irIfThen(builtins.unitType, irEquals(irGet(name), key),
                irReturn(irImplicitCast(argument, builtins.anyNType)))
        }
        +irReturn(irNull())
    }
    return irCall(symbols.links(parent).orderedAnnotationDefaults).apply {
        arguments[0] = ownerToken(type)
        arguments[1] = load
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
    ctor: IrConstructor, saved: List<IrVariable?>, defaults: IrVariable,
): IrExpression {
    if (saved.all { it == null }) return irImplicitCast(irGet(defaults), defaults.type.makeNotNull())
    val builtins = plugin.irBuiltIns
    return lambda(plugin, parent, builtins.stringType, builtins.anyNType) { _, name ->
        for ((i, value) in saved.withIndex()) {
            if (value == null) continue
            val key = irString(ctor.parameters[i].name.asString())
            +irIfThen(builtins.unitType, irEquals(irGet(name), key),
                irReturn(irImplicitCast(irGet(value), builtins.anyNType)))
        }
        +irReturn(readElement(symbols, defaults, irGet(name)))
    }
}
