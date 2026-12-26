package io.heapy.reflekt.plugin

import io.heapy.reflekt.contract.IndexFormat
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrInstanceInitializerCallImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import java.security.MessageDigest
import io.heapy.reflekt.ClassModifiers

internal class Discovery(private val configuration: CompilerConfiguration) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        val symbols = CompilerSymbols(pluginContext)
        if (!symbols.compatible(configuration)) return
        val lowering = ReflectionLowering(pluginContext, configuration, symbols)
        moduleFragment.transformChildren(lowering, null)
        lowering.coverage.finish()
        val generator = IndexGenerator(pluginContext, configuration.get(includesKey, emptySet()), symbols)
        for (file in moduleFragment.files) generator.generate(file, moduleFragment.name.asString())
    }
}

private class IndexGenerator(
    private val context: IrPluginContext, private val includes: Set<String>, private val symbols: CompilerSymbols,
) {
    private val prefixes = includes.filter { it.endsWith(".*") }.map { it.dropLast(1) }

    private fun included(declaration: IrDeclarationWithName): Boolean {
        if (includes.isEmpty()) return true
        val name = declaration.fqNameWhenAvailable?.asString() ?: return false
        return name in includes || prefixes.any(name::startsWith)
    }

    private val builtins = context.irBuiltIns
    private val details = DetailGenerator(context, symbols.runtime("MetadataBuilder"), symbols)
    private val provider = symbols.runtime("ReflektIndex")
    private val names = symbols.runtime(IndexFormat.METADATA.substringAfterLast('.')).constructors.single()
    private val sink = symbols.runtime("IndexSink")
    private val register = provider.functions.single { it.name.asString() == "register" }
    private val addType = sink.functions.single { it.name.asString() == "addType" }
    private val typeOf = context.finderForBuiltins()
        .findFunctions(CallableId(FqName("kotlin.reflect"), Name.identifier("typeOf"))).single()
    private val addProperty = sink.functions.single { it.name.asString() == "addProperty" }
    private val addFunction = sink.functions.single { it.name.asString() == "addFunction" }

    fun generate(file: IrFile, moduleName: String) {
        val classes = mutableListOf<IrClass>()
        fun collect(container: IrDeclarationContainer) {
            for (type in container.declarations.filterIsInstance<IrClass>()) {
                if (type.visibility != DescriptorVisibilities.PUBLIC || type.kind == ClassKind.ENUM_ENTRY) continue
                if (included(type)) classes += type
                collect(type)
            }
        }
        collect(file)
        val functions = file.declarations.filterIsInstance<IrSimpleFunction>().filter {
            included(it) && it.visibility == DescriptorVisibilities.PUBLIC && it.typeParameters.none { p -> p.isReified } &&
                it.origin == IrDeclarationOrigin.DEFINED && it.parameters.none { p -> p.kind == IrParameterKind.Context }
        }
        val properties = file.declarations.filterIsInstance<IrProperty>().filter { prop ->
            val getter = prop.getter
            included(prop) && getter != null && getter.visibility == DescriptorVisibilities.PUBLIC && !prop.isDelegated &&
                getter.typeParameters.isEmpty() && getter.parameters.none { it.kind == IrParameterKind.Context } &&
                (!prop.isVar || prop.setter?.visibility == DescriptorVisibilities.PUBLIC)
        }
        if (classes.isEmpty() && functions.isEmpty() && properties.isEmpty()) return

        // A Lite file facade must never expose a partial list as its entire member set.
        val completeFacade = file.declarations.none { it is IrProperty || it is IrSimpleFunction && it !in functions } &&
            file.annotations.none { it.classSymbol.owner.fqNameWhenAvailable?.asString() == "kotlin.jvm.JvmMultifileClass" }

        // Keep ownership with the original file so Kotlin IC removes stale providers on deletion.
        val id = listOf(moduleName, file.packageFqName, file.fileEntry.name.substringAfterLast('/'),
            classes.firstOrNull()?.name ?: functions.firstOrNull()?.name ?: properties.first().name).joinToString("/")
        val suffix = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
        val index = context.irFactory.buildClass { name = Name.identifier("ReflektIndex_$suffix") }.apply {
            parent = file
            superTypes = listOf(provider.defaultType)
            createThisReceiverParameter()
        }
        with(DeclarationIrBuilder(context, index.symbol)) {
            index.annotations += irAnnotation(names.symbol).apply {
                arguments[0] = irInt(IndexFormat.VERSION)
                arguments[1] = irString(classes.joinToString("\n") { requireNotNull(it.fqNameWhenAvailable).asString() })
            }
        }
        index.addConstructor { isPrimary = true }.apply {
            body = DeclarationIrBuilder(context, symbol).irBlockBody {
                +irDelegatingConstructorCall(builtins.anyClass.owner.constructors.single())
                +IrInstanceInitializerCallImpl(startOffset, endOffset, index.symbol, builtins.unitType)
            }
        }
        index.addFunction(IndexFormat.METHOD, builtins.intType).apply {
            overriddenSymbols = listOf(provider.functions.single { it.name.asString() == IndexFormat.METHOD }.symbol)
            body = DeclarationIrBuilder(context, symbol).irBlockBody { +irReturn(irInt(IndexFormat.VERSION)) }
        }
        val method = index.addFunction("register", builtins.unitType)
        method.overriddenSymbols = listOf(register.symbol)
        val target = method.addValueParameter("sink", sink.defaultType)
        method.body = DeclarationIrBuilder(context, method.symbol).irBlockBody {
            fun signature(function: IrFunction) = irCall(typeOf).apply {
                typeArguments[0] = builtins.functionN(function.parameters.size)
                    .typeWith(function.parameters.map { it.type.eraseTypeParameters() } + function.returnType.eraseTypeParameters())
            }
            for (type in classes) {
                val reference = IrClassReferenceImpl(startOffset, endOffset, builtins.kClassClass.starProjectedType,
                    type.symbol, type.symbol.starProjectedType)
                +irCall(addType).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = reference
                    arguments[2] = irString(type.annotationNames())
                    arguments[3] = irString(ancestors(type, file))
                    arguments[4] = if (type.kind == ClassKind.OBJECT) {
                        objectSupplier(type, method)
                    } else irNull(addType.parameters[4].type)
                    arguments[5] = irInt(type.modifiers())
                    val constructors = details.constructors(this@irBlockBody, method, type)
                    arguments[6] = constructors ?: irNull(addType.parameters[6].type)
                    arguments[7] = details.generate(this@irBlockBody, method, type, constructors != null)
                }
            }
            for (property in properties) {
                val reference = details.property(this, method, property) ?: continue
                +irCall(addProperty).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = reference
                    arguments[2] = details.topLevelProperty(this@irBlockBody, method, property)
                }
            }
            for (function in functions) {
                val reference = callable(this@IndexGenerator.context, method, function)
                +irCall(addFunction).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = reference
                    arguments[2] = irString(function.annotationNames())
                    arguments[3] = signature(function)
                    arguments[6] = irBoolean(completeFacade)
                    arguments[5] = irBoolean(function.typeParameters.isEmpty() && !function.isSuspend)
                    arguments[4] = details.topLevel(this@irBlockBody, method, function)
                }
            }
        }
        file.declarations.add(index)
    }

    private fun IrClass.modifiers(): Int {
        var flags = when (modality) {
            Modality.ABSTRACT -> ClassModifiers.ABSTRACT
            Modality.SEALED -> ClassModifiers.SEALED
            Modality.FINAL -> ClassModifiers.FINAL
            Modality.OPEN -> ClassModifiers.OPEN
        }
        flags = flags or when (kind) {
            ClassKind.CLASS -> if (modality == Modality.ABSTRACT || modality == Modality.SEALED) 0 else ClassModifiers.CONCRETE
            ClassKind.OBJECT -> ClassModifiers.OBJECT
            ClassKind.ENUM_CLASS -> ClassModifiers.ENUM
            else -> 0
        }
        if (isData) flags = flags or ClassModifiers.DATA
        if (isCompanion) flags = flags or ClassModifiers.COMPANION
        if (isFun) flags = flags or ClassModifiers.FUN
        if (isInner) flags = flags or ClassModifiers.INNER
        if (isValue) flags = flags or ClassModifiers.VALUE
        return flags
    }

    private fun IrBuilderWithScope.objectSupplier(type: IrClass, method: IrSimpleFunction): IrExpression {
        val plugin = this@IndexGenerator.context
        val getter = plugin.irFactory.buildFun {
            name = Name.special("<anonymous>")
            returnType = builtins.anyType
            visibility = DescriptorVisibilities.LOCAL
            origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
        }.apply {
            parent = method
            body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
                +irReturn(irGetObjectValue(type.defaultType, type.symbol))
            }
        }
        return IrFunctionExpressionImpl(startOffset, endOffset, builtins.functionN(0).typeWith(builtins.anyType),
            getter, IrStatementOrigin.LAMBDA)
    }

    private fun ancestors(type: IrClass, file: IrFile): String {
        val names = linkedSetOf<String>()
        fun visit(current: IrClass) {
            val name = current.fqNameWhenAvailable?.asString() ?: return
            if (!names.add(name)) return
            if (current != type) context.recordLookup(current, file)
            current.superTypes.forEach { it.classOrNull?.owner?.let(::visit) }
        }
        visit(type)
        names += "kotlin.Any"
        return names.joinToString("\n")
    }

    private fun IrAnnotationContainer.annotationNames() =
        annotations.mapNotNull { it.type.classOrNull?.owner?.fqNameWhenAvailable?.asString() }.joinToString("\n")

}

// The adapter lives outside the declaring class. Only its JVM invocation uses erased types.
// Metadata in DetailGenerator retains the original type parameters and projections.
internal fun IrBuilderWithScope.adapterCall(target: IrFunction) =
    irCall(target.symbol, target.returnType.eraseTypeParameters()).apply {
        val parameters = if (target is IrConstructor) target.parentAsClass.typeParameters else target.typeParameters
        parameters.forEachIndexed { index, parameter ->
            typeArguments[index] = parameter.defaultType.eraseTypeParameters()
        }
    }

internal fun wrapper(plugin: IrPluginContext, parentFunction: IrDeclarationParent, target: IrFunction) =
    plugin.irFactory.buildFun {
        name = Name.special("<anonymous>")
        isSuspend = target.isSuspend
        returnType = target.returnType.eraseTypeParameters()
        visibility = DescriptorVisibilities.LOCAL
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
    }.apply {
        parent = parentFunction
        for ((index, parameter) in target.parameters.withIndex()) addValueParameter("arg$index", parameter.type.eraseTypeParameters())
        body = DeclarationIrBuilder(plugin, symbol).irBlockBody {
            +irReturn(adapterCall(target).apply {
                for ((i, parameter) in parameters.withIndex()) arguments[i] = irGet(parameter)
            })
        }
    }

internal fun IrBuilderWithScope.callable(plugin: IrPluginContext, parentFunction: IrDeclarationParent, target: IrFunction): IrExpression {
    val builtins = plugin.irBuiltIns
    val wrapper = wrapper(plugin, parentFunction, target)
    val arity = target.parameters.size
    return irRichFunctionReference(
        invokeFunction = wrapper,
        superType = (if (target.isSuspend) builtins.kSuspendFunctionN(arity) else builtins.kFunctionN(arity)).typeWith(wrapper.parameters.map { it.type } + wrapper.returnType),
        reflectionTargetSymbol = target.symbol,
        overriddenFunctionSymbol = (if (target.isSuspend) builtins.suspendFunctionN(arity) else builtins.functionN(arity)).selectSAMOverriddenFunction().symbol,
        captures = emptyList(),
        origin = null,
    )
}
