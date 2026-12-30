package io.heapy.reflekt.plugin.symbols

import io.heapy.reflekt.contract.IndexFormat
import org.jetbrains.kotlin.backend.common.extensions.DeclarationFinder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.impl.makeTypeProjection
import org.jetbrains.kotlin.ir.util.classId
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.types.Variance

/** Match the producer's Kotlin contracts before writing positional arguments into an IR call. */
internal class IndexMethods(
    private val symbols: CompilerSymbols, private val builtins: IrBuiltIns, private val finder: DeclarationFinder,
) {
    private val checked = mutableMapOf<String, IrSimpleFunction>()
    private val token = builtins.kClassClass.starProjectedType
    private val type = builtins.kTypeClass.defaultType
    private val callable = builtins.kCallableClass.starProjectedType
    private val text = builtins.stringType
    private val int = builtins.intType
    private val bool = builtins.booleanType
    private val variance by lazy { symbols.standardType("kotlin.reflect.KVariance") }
    private val projection by lazy { symbols.standardType("kotlin.reflect.KTypeProjection") }
    private val annotations = builtins.listClass.typeWith(builtins.annotationType)
    private val invoke = builtins.functionN(1).typeWith(symbols.argumentSlots, builtins.anyNType)
    private val details by lazy { builtins.functionN(1).typeWith(builder.symbol.defaultType, builtins.unitType) }

    private fun array(element: IrType) =
        builtins.arrayClass.typeWithArguments(listOf(makeTypeProjection(element, Variance.OUT_VARIANCE)))

    private fun method(
        name: String, vararg inputs: IrType, result: IrType = builtins.unitType, owner: IrClass = builder,
        varargElement: IrType? = null,
    ): IrSimpleFunction {
        val id = CallableId(requireNotNull(owner.classId), Name.identifier(name))
        val function = finder.findFunctions(id).singleOrNull()?.owner
            ?: throw RuntimeMismatch("method ${owner.name}.$name")
        val slots = function.parameters
        if (!function.isRuntimeVisible() || function.isSuspend || function.typeParameters.isNotEmpty() ||
            function.returnType != result || slots.size != inputs.size + 1 ||
            slots.first().kind != IrParameterKind.DispatchReceiver || inputs.indices.any { i ->
                val slot = slots[i + 1]
                val element = if (i == inputs.lastIndex) varargElement else null
                slot.kind != IrParameterKind.Regular || slot.type != inputs[i] || slot.varargElementType != element
            }) throw RuntimeMismatch("method ${owner.name}.$name", "Incompatible")
        return function
    }

    private fun requiredClass(name: String) = finder.findClass(ClassId.topLevel(FqName(name)))?.owner
        ?: throw RuntimeMismatch("class $name")

    private fun providerInterface(name: String) = requiredClass("${IndexFormat.NAMESPACE}.$name").also {
        if (it.kind != ClassKind.INTERFACE || it.typeParameters.isNotEmpty()) throw RuntimeMismatch("interface $name", "Incompatible")
    }

    val builder by lazy { requiredClass("io.heapy.reflekt.metadata.MetadataBuilder") }
    val provider by lazy { providerInterface("ReflektIndex") }
    val sink by lazy { providerInterface("IndexSink") }
    val names by lazy {
        val metadata = requiredClass(IndexFormat.METADATA)
        finder.findConstructors(ClassId.topLevel(FqName(IndexFormat.METADATA))).singleOrNull()?.owner?.takeIf {
            metadata.kind == ClassKind.ANNOTATION_CLASS && it.parameters.map { p -> p.type } == listOf(int, text)
        } ?: throw RuntimeMismatch("annotation ${metadata.name}", "Incompatible")
    }
    val format by lazy { method(IndexFormat.METHOD, result = int, owner = provider) }
    val register by lazy { method("register", sink.symbol.defaultType, owner = provider) }
    val addType by lazy {
        val instance = builtins.functionN(0).typeWith(builtins.anyType).makeNullable()
        method("addType", token, text, text, instance, int, details.makeNullable(), details, owner = sink)
    }
    val addProperty by lazy { method("addProperty", builtins.kPropertyClass.starProjectedType, details, owner = sink) }
    val addFunction by lazy {
        method("addFunction", builtins.kFunctionClass.starProjectedType, text, type, details, bool, bool, owner = sink)
    }

    fun metadata(name: String) = checked.getOrPut(name) {
        when (name) {
            "plainClass" -> method(name, token)
            "valueArgument" -> method(name, token, bool, builtins.functionN(0).typeWith(builtins.anyType))
            "annotationDefaults" -> method(name, builtins.functionN(1).typeWith(text, builtins.anyNType))
            "deferredClassAnnotations", "fieldAnnotations" -> method(name, builtins.functionN(0).typeWith(annotations))
            "deferredAnnotations" -> method(name, bool, bool, builtins.functionN(0).typeWith(annotations),
                result = annotations)
            "annotations" -> method(name, annotations)
            "nestedClassHeaders" -> method(name, builtins.listClass.typeWith(token), token.makeNullable())
            "signatureHeaders" -> method(name, text, bool, builtins.listClass.typeWith(token))
            "superclasses", "allSuperclasses", "nestedClasses", "sealedSubclasses" ->
                method(name, builtins.listClass.typeWith(token))
            "supertypes" -> method(name, builtins.listClass.typeWith(type))
            "allSupertypes" -> method(name, builtins.listClass.typeWith(builtins.listClass.typeWith(type)))
            "starProjectedType" -> method(name, type)
            "typeParameters" -> method(name, builtins.listClass.typeWith(symbols.standardType("kotlin.reflect.KTypeParameter")))
            "companionObject" -> method(name, token.makeNullable())
            "complete" -> method(name, int)
            "declare" -> method(name, builtins.anyType, text, variance)
            "bounds" -> method(name, int, array(type), varargElement = type)
            "definiteParameterType" -> method(name, int, result = type)
            "parameterType" -> method(name, int, bool, result = type)
            "missingType" -> method(name, requiredClass("java.lang.NoClassDefFoundError").symbol.defaultType, bool, result = type)
            "classType" -> method(name, token, bool, bool, array(projection), result = type, varargElement = projection)
            "projectedClassType" -> method(name, token, bool, bool, builtins.intArray.defaultType, array(projection),
                result = type, varargElement = projection)
            "extensionType" -> method(name, type, symbols.standardType("kotlin.ExtensionFunctionType"), result = type)
            "projection" -> method(name, variance.makeNullable(), type.makeNullable(), result = projection)
            "add" -> method(name, callable, type, int, annotations.makeNullable(), invoke)
            "inheritedFrom" -> method(name, builtins.intArray.defaultType, varargElement = int)
            "annotationType" -> {
                val element = makeTypeProjection(builtins.annotationType, Variance.OUT_VARIANCE)
                method(name, builtins.kClassClass.typeWithArguments(listOf(element)).makeNullable(), text)
            }
            "addPlain" -> method(name, callable, int, type, type.makeNullable(), type.makeNullable(), invoke)
            "addShared" -> method(name, callable, int, type, type.makeNullable(), type.makeNullable())
            "plainParameter" -> method(name, text.makeNullable(), int)
            "addAnyMethod" -> method(name, token, text, int)
            "getterAnnotations" -> method(name, annotations.makeNullable())
            "delegate" -> method(name, invoke)
            "parameter" -> method(name, text.makeNullable(), int, annotations.makeNullable())
            "erasedParameter" -> method(name, text.makeNullable(), int, annotations.makeNullable(),
                token.makeNullable(), token.makeNullable())
            else -> error("Unregistered metadata method $name")
        }
    }
}
