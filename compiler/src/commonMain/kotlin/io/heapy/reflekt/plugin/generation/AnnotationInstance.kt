package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.lower.getFileClassInfo
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrInstanceInitializerCallImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrThrowImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.Name

internal fun IrFile.annotationOwner(): String {
    val source = declarations.filterIsInstance<IrClass>().firstOrNull { !it.origin.isSynthetic }?.fqNameWhenAvailable
    return if (source == null) "part/${getFileClassInfo().fileClassFqName}" else "type/$source"
}

/** Materialize an annotation from resolved arguments. Null denotes a removed declaration default. */
internal fun IrBuilderWithScope.annotationInstance(
    plugin: IrPluginContext, symbols: CompilerSymbols, enclosing: IrDeclarationParent,
    ctor: IrConstructor, values: List<IrExpression>,
): IrExpression {
    val file = (enclosing as? IrFile) ?: (enclosing as IrDeclaration).file
    val owner = ctor.parentAsClass
    val implementation = annotationClass(plugin, symbols, ctor, file)
    val instance = irCallConstructor(implementation.constructors.single().symbol, emptyList()).apply {
        values.forEachIndexed { index, value -> arguments[index] = irImplicitCast(value, plugin.irBuiltIns.anyNType) }
    }
    return irImplicitCast(instance, owner.defaultType)
}

internal fun annotationClass(
    plugin: IrPluginContext, symbols: CompilerSymbols, ctor: IrConstructor, file: IrFile,
): IrClass {
    val owner = ctor.parentAsClass
    return symbols.annotationClass(file, owner) {
        val id = generatedSuffix("${file.annotationOwner()}/${owner.fqNameWhenAvailable}")
        AnnotationInstance(plugin, symbols, ctor).generate(file, "ReflektAnnotation_$id")
    }
}

private class AnnotationInstance(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    private val ctor: IrConstructor,
) {
    private val builtins = plugin.irBuiltIns
    private val owner = ctor.parentAsClass
    private val token = symbols.javaClassGetter.owner.returnType.classOrFail
    private val classType = token.starProjectedType

    fun generate(file: IrFile, label: String): IrClass {
        val implementation = plugin.irFactory.buildClass {
            name = Name.identifier(label)
            visibility = DescriptorVisibilities.PRIVATE
            origin = IrDeclarationOriginImpl("REFLEKT_ANNOTATION", isSynthetic = true)
        }.apply {
            parent = file
            superTypes = listOf(owner.defaultType)
            createThisReceiverParameter()
        }
        val fields = ctor.parameters.indices.map { index ->
            implementation.addField("value$index", builtins.anyNType, DescriptorVisibilities.PRIVATE).apply { isFinal = true }
        }
        implementation.addConstructor { isPrimary = true }.apply {
            val input = fields.map { addValueParameter(it.name.asString(), it.type) }
            body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
                +irDelegatingConstructorCall(builtins.anyClass.owner.constructors.single())
                +IrInstanceInitializerCallImpl(startOffset, endOffset, implementation.symbol, builtins.unitType)
                fields.forEachIndexed { index, field ->
                    val value = jvmAnnotationValue(plugin, symbols, this@apply, ctor.parameters[index].type, irGet(input[index]))
                    +irSetField(irGet(requireNotNull(implementation.thisReceiver)), field, value)
                }
            }
        }
        implementation.addFunction("annotationType", token.typeWith(owner.defaultType)).apply {
            body = DeclarationIrBuilder(plugin, symbol).irBlockBody { +irReturn(javaToken(symbols, owner)) }
        }
        val getters = ctor.parameters.mapIndexed { index, parameter ->
            getter(implementation, fields[index], parameter)
        }
        AnnotationObject(plugin, symbols, ctor, implementation, fields, getters).generate()
        return implementation
    }

    private fun getter(implementation: IrClass, field: IrField, parameter: IrValueParameter): IrSimpleFunction {
        val label = parameter.name.asString()
        val type = parameter.type
        val element = if (type.isArray()) (type as IrSimpleType).arguments.single().typeOrNull else null
        val result = when {
            type.classOrNull == builtins.kClassClass -> classType
            element?.classOrNull == builtins.kClassClass -> builtins.arrayClass.typeWith(classType)
            else -> type
        }
        val method = implementation.addFunction(label, result)
        method.body = DeclarationIrBuilder(plugin, method.symbol).irBlockBody {
            val value = irTemporary(irGetField(irGet(requireNotNull(method.dispatchReceiverParameter)), field))
            val exception = irCallConstructor(symbols.incompleteAnnotation, emptyList()).apply {
                arguments[0] = javaToken(symbols, owner)
                arguments[1] = irString(label)
            }
            val report = IrThrowImpl(startOffset, endOffset, builtins.nothingType, exception)
            val cast = irAs(irGet(value), result)
            val answer = if (result.isArray() || result.classOrNull in builtins.primitiveArrayElementTypes)
                arrayCopy(cast) else cast
            +irReturn(irIfNull(result, irGet(value), report, answer))
        }
        return method
    }

    private fun IrBuilderWithScope.arrayCopy(value: IrExpression) = irBlock(resultType = value.type) {
        val array = value.type.classOrFail.owner
        val input = irTemporary(value)
        val size = requireNotNull(array.properties.single { it.name.asString() == "size" }.getter)
        val length = irCall(size).apply { arguments[0] = irGet(input) }
        val copy = irCall(symbols.method(array, "clone").symbol, value.type).apply { arguments[0] = irGet(input) }
        +irIfThenElse(value.type, irEquals(length, irInt(0)), irGet(input), copy)
    }
}

internal fun IrBuilderWithScope.javaToken(symbols: CompilerSymbols, owner: IrClass): IrCall {
    val type = symbols.javaClassGetter.owner.returnType.classOrFail.typeWith(owner.defaultType)
    return irCall(symbols.javaClassGetter, type).apply {
        typeArguments[0] = owner.defaultType
        arguments[0] = ownerToken(owner)
    }
}

// Kotlin KClass equality merges int.class and Integer.class. JVM annotations must distinguish
// them in getters, equality and hashes, including in an array or when comparing across files.
internal fun IrBuilderWithScope.jvmAnnotationValue(
    plugin: IrPluginContext, symbols: CompilerSymbols, enclosing: IrFunction, type: IrType, value: IrExpression,
): IrExpression {
    val builtins = plugin.irBuiltIns
    val element = if (type.isArray()) (type as IrSimpleType).arguments.single().typeOrNull else null
    if ((element ?: type).classOrNull != builtins.kClassClass) return irImplicitCast(value, builtins.anyNType)
    val classType = symbols.javaClassGetter.owner.returnType.classOrFail.starProjectedType
    fun IrBuilderWithScope.token(input: IrExpression) = irCall(symbols.javaClassGetter, classType).apply {
        typeArguments[0] = builtins.anyType
        arguments[0] = irImplicitCast(input, builtins.kClassClass.typeWith(builtins.anyType))
    }
    return irBlock(resultType = builtins.anyNType) {
        val raw = irTemporary(value)
        val cast = irAs(irGet(raw), type)
        val converted = if (element == null) token(cast) else irBlock(resultType = builtins.arrayClass.typeWith(classType)) {
            val input = irTemporary(cast)
            val init = lambda(plugin, enclosing, builtins.intType, classType) { _, i ->
                +irReturn(token(irCall(symbols.arrayGet.symbol, element).apply {
                    arguments[0] = irGet(input)
                    arguments[1] = irGet(i)
                }))
            }
            +irCallConstructor(symbols.arrayConstructor.symbol, listOf(classType)).apply {
                this.type = builtins.arrayClass.typeWith(classType)
                arguments[0] = irCall(symbols.arraySize.symbol).apply { arguments[0] = irGet(input) }
                arguments[1] = init
            }
        }
        +irIfNull(builtins.anyNType, irGet(raw), irNull(), irImplicitCast(converted, builtins.anyNType))
    }
}
