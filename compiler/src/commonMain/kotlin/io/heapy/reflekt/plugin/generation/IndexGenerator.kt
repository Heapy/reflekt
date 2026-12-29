package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.optimization.SharedReferences
import io.heapy.reflekt.plugin.analysis.*
import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.model.CLASS_JVM_MEMBER_DISPATCH
import io.heapy.reflekt.model.CLASS_SUBSTITUTE_VARIANCE
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.lower.getFileClassInfo
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrCatchImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrInstanceInitializerCallImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.Name
import java.security.MessageDigest

internal class IndexGenerator(
    private val context: IrPluginContext, private val symbols: CompilerSymbols, scope: IndexScope,
    disabled: Set<Optimization>, references: SharedReferences?,
) {
    private val memberPolicy = (if (lookupJvmMethodAnnotations) CLASS_JVM_MEMBER_DISPATCH else 0) or
        (if (substituteDeclarationVariance) CLASS_SUBSTITUTE_VARIANCE else 0)
    private val lookups = scope.lookups
    private val builtins = context.irBuiltIns
    private val details = MetadataGenerator(context, symbols, scope, disabled,
        references?.let { SharedReferenceGenerator(context, symbols, it) })
    private val provider = symbols.runtime("ReflektIndex")
    private val names = symbols.runtime(IndexFormat.METADATA.substringAfterLast('.')).constructors.single()
    private val sink = symbols.runtime("IndexSink")
    private val register = symbols.method(provider, "register")
    private val addType = symbols.method(sink, "addType")
    private val typeOf = symbols.typeOf
    private val addProperty = symbols.method(sink, "addProperty")
    private val addFunction = symbols.method(sink, "addFunction")

    fun generate(plan: FileIndex, moduleName: String) {
        // Use the owning JVM declaration. Equal source basenames and overloaded functions may share a package.
        // Kotlin IC removes providers with their original file. Never put checkout paths in the key.
        val owner = plan.classes.firstOrNull()?.fqNameWhenAvailable
        val id = if (owner != null) "$moduleName/type/$owner"
        else "$moduleName/part/${plan.file.getFileClassInfo().fileClassFqName}"
        val suffix = generatedSuffix(id)
        plan.forEachPart { part, names, number ->
            // The linker sorts by provider name. Keep the order of declarations within a file.
            val key = if (number == null) suffix else suffix.take(20) + number.toString(16).padStart(4, '0')
            generatePart(part, names, key)
        }
    }

    private fun generatePart(plan: FileIndex, classNames: String, suffix: String) {
        val (file, classes, functions, properties, completeFacade) = plan
        val index = context.irFactory.buildClass { name = Name.identifier("ReflektIndex_$suffix") }.apply {
            parent = file
            superTypes = listOf(provider.defaultType)
            createThisReceiverParameter()
        }
        with(DeclarationIrBuilder(context, index.symbol)) {
            index.annotations += irAnnotation(names.symbol).apply {
                arguments[0] = irInt(IndexFormat.VERSION)
                arguments[1] = irString(classNames)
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
                +isolate(symbols, method, type, irCall(addType).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = reference
                    arguments[2] = irString(type.annotationNames())
                    arguments[3] = irString(this@IndexGenerator.lookups.ancestry(type, file)
                        .mapNotNull { it.fqNameWhenAvailable?.asString() }.joinToString("\n"))
                    arguments[4] = if (type.kind == ClassKind.OBJECT) {
                        supplier(this@IndexGenerator.context, method) { irGetObjectValue(type.defaultType, type.symbol) }
                    } else irNull(addType.parameters[4].type)
                    arguments[5] = irInt(plan.modifiers.getValue(type) or memberPolicy)
                    val constructors = details.constructors(this@irBlockBody, method, type)
                    arguments[6] = constructors ?: irNull(addType.parameters[6].type)
                    arguments[7] = details.generate(this@irBlockBody, method, type, constructors != null)
                })
            }
            for (property in properties) {
                val reference = details.property(this, method, property) ?: continue
                +isolate(symbols, method, property, irCall(addProperty).apply {
                    arguments[0] = irGet(target)
                    arguments[1] = reference
                    arguments[2] = details.topLevelProperty(this@irBlockBody, method, property)
                })
            }
            for (function in functions) {
                val reference = callable(this@IndexGenerator.context, method, function, symbols)
                +isolate(symbols, method, function, irCall(addFunction).apply {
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
}

/** Only an absent class is optional. The runtime rethrows initialization and linkage failures. */
internal fun IrBuilderWithScope.isolate(
    symbols: CompilerSymbols, parent: IrDeclarationParent, source: IrDeclarationWithName,
    registration: IrExpression, fallback: IrExpression? = null,
): IrExpression {
    val unavailable = symbols.links(parent).unavailable
    val missing = buildVariable(parent, startOffset, endOffset, IrDeclarationOrigin.CATCH_PARAMETER,
        Name.identifier("missing"), unavailable.owner.parameters.first().type)
    val report = irCall(unavailable).apply {
        arguments[0] = irGet(missing)
        arguments[1] = irString(source.fqNameWhenAvailable?.asString() ?: source.name.asString())
    }
    val handler = if (fallback == null) report else irBlock(resultType = fallback.type) {
        +report
        +fallback
    }
    return irTry(handler.type, registration, listOf(IrCatchImpl(startOffset, endOffset, missing, handler)), null)
}

internal fun IrAnnotationContainer.annotationNames() =
    annotations.mapNotNull { it.type.classOrNull?.owner?.fqNameWhenAvailable?.asString() }.joinToString("\n")

internal fun generatedSuffix(id: String): String =
    MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
