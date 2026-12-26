package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.*
import io.heapy.reflekt.contract.IndexFormat
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrCatchImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrInstanceInitializerCallImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.Name
import java.security.MessageDigest

internal class IndexGenerator(
    private val context: IrPluginContext, private val symbols: CompilerSymbols,
) {
    private val builtins = context.irBuiltIns
    private val details = MetadataGenerator(context, symbols.runtime("MetadataBuilder"), symbols)
    private val provider = symbols.runtime("ReflektIndex")
    private val names = symbols.runtime(IndexFormat.METADATA.substringAfterLast('.')).constructors.single()
    private val sink = symbols.runtime("IndexSink")
    private val register = symbols.method(provider, "register")
    private val unavailable = symbols.helper("unavailableDeclaration")
    private val addType = symbols.method(sink, "addType")
    private val typeOf = symbols.typeOf
    private val addProperty = symbols.method(sink, "addProperty")
    private val addFunction = symbols.method(sink, "addFunction")

    fun generate(plan: FileIndex, moduleName: String) {
        val (file, classes, functions, properties, completeFacade) = plan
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
            overriddenSymbols = listOf(symbols.method(provider, IndexFormat.METHOD).symbol)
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
                +isolate(method, type, irCall(addType).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = reference
                    arguments[2] = irString(type.annotationNames())
                    arguments[3] = irString(ancestors(type, file))
                    arguments[4] = if (type.kind == ClassKind.OBJECT) {
                        objectSupplier(type, method)
                    } else irNull(addType.parameters[4].type)
                    arguments[5] = irInt(type.modifierBits())
                    val constructors = details.constructors(this@irBlockBody, method, type)
                    arguments[6] = constructors ?: irNull(addType.parameters[6].type)
                    arguments[7] = details.generate(this@irBlockBody, method, type, constructors != null)
                })
            }
            for (property in properties) {
                val reference = details.property(this, method, property) ?: continue
                +isolate(method, property, irCall(addProperty).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = reference
                    arguments[2] = details.topLevelProperty(this@irBlockBody, method, property)
                })
            }
            for (function in functions) {
                val reference = callable(this@IndexGenerator.context, method, function)
                +isolate(method, function, irCall(addFunction).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = reference
                    arguments[2] = irString(function.annotationNames())
                    arguments[3] = signature(function)
                    arguments[6] = irBoolean(completeFacade)
                    arguments[5] = irBoolean(function.typeParameters.isEmpty() && !function.isSuspend)
                    arguments[4] = details.topLevel(this@irBlockBody, method, function)
                })
            }
        }
        file.declarations.add(index)
    }

    /** Resolve optional JVM types inside the declaration's own exception boundary. */
    private fun IrBuilderWithScope.isolate(
        parent: IrSimpleFunction, source: IrDeclarationWithName, registration: IrExpression,
    ): IrExpression {
        val missing = buildVariable(parent, startOffset, endOffset, IrDeclarationOrigin.CATCH_PARAMETER,
            Name.identifier("missing"), unavailable.owner.parameters.first().type)
        val report = irCall(unavailable).apply {
            arguments[0] = irGet(missing)
            arguments[1] = irString(source.fqNameWhenAvailable?.asString() ?: source.name.asString())
        }
        return irTry(builtins.unitType, registration,
            listOf(IrCatchImpl(startOffset, endOffset, missing, report)), null)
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
