package io.heapy.reflekt.plugin.symbols

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.plugin.recognition.Form
import io.heapy.reflekt.plugin.recognition.Signature
import org.jetbrains.kotlin.backend.common.extensions.DeclarationFinder
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.MessageCollectorAccess
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationParent
import org.jetbrains.kotlin.ir.declarations.IrEnumEntry
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrAnnotation
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.impl.IrGetEnumValueImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrFail
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.defaultType
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.types.impl.makeTypeProjection
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.types.typeWithArguments
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.fileOrNull
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.util.properties
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.types.Variance

internal class RuntimeMismatch(symbol: String, problem: String = "Missing or ambiguous") :
    IllegalStateException("Reflekt runtime mismatch. $problem $symbol. Align Reflekt compiler and runtime artifacts.")

internal fun DeclarationFinder.requiredFunction(pkg: String, name: String): IrSimpleFunctionSymbol =
    findFunctions(CallableId(FqName(pkg), Name.identifier(name))).singleOrNull()
        ?: throw RuntimeMismatch("function $pkg.$name")

internal const val LITE_BRIDGE = "io.heapy.reflekt.lite"
internal val bridgePackages = listOf(
    IndexFormat.NAMESPACE, "io.heapy.reflekt.invocation", "io.heapy.reflekt.resolution",
    "io.heapy.reflekt.runtime", LITE_BRIDGE,
)

internal fun DeclarationFinder.requiredHelper(name: String): IrSimpleFunctionSymbol {
    val identifier = Name.identifier(name)
    return bridgePackages.flatMap { findFunctions(CallableId(FqName(it), identifier)) }.singleOrNull()
        ?: throw RuntimeMismatch("helper $name")
}

internal class AnnotationFactory(val create: IrSimpleFunction, val default: IrSimpleFunction)

/** Symbols belong to a single IR generation. Never share them between compiler invocations. */
internal class CompilerSymbols(private val plugin: IrPluginContext) {
    val binaryArguments = mutableMapOf<IrClass, Map<IrAnnotation, IrAnnotation>>()
    val annotatedReceivers = mutableMapOf<IrValueParameter, Boolean>()
    val binaryMethods = mutableMapOf<IrClass, Map<String, List<String>>>()
    val binaryDefaults = mutableMapOf<IrClass, Map<IrValueParameter, IrExpression>>()
    val annotationFactories = mutableMapOf<IrClass, AnnotationFactory>()
    val annotationDefaults = mutableMapOf<IrClass, Map<IrValueParameter, IrSimpleFunction>>()
    private val bySource = mutableMapOf<IrFile?, RuntimeFunctions>()
    private val methods = mutableMapOf<Pair<IrClass, String>, IrSimpleFunction>()
    private val getters = mutableMapOf<Pair<IrClass, String>, IrSimpleFunction>()
    private val namespace = FqName(IndexFormat.NAMESPACE)

    // A cached symbol also caches its lookup. Each source emitting a call needs its own dependency.
    fun links(parent: IrDeclarationParent): RuntimeFunctions {
        val file = parent as? IrFile ?: (parent as? IrDeclaration)?.fileOrNull
        return bySource.getOrPut(file) {
            val finder = file?.let(plugin::finderForSource) ?: plugin.finderForBuiltins()
            RuntimeFunctions(this, plugin.irBuiltIns, finder)
        }
    }

    private fun find(name: String, owner: FqName = namespace) = plugin.finderForBuiltins()
        .findClass(ClassId.topLevel(owner.child(Name.identifier(name))))?.owner

    @OptIn(MessageCollectorAccess::class)
    fun compatible(configuration: CompilerConfiguration): Boolean {
        val metadata = find("ReflektIndex")?.getAnnotation(FqName(IndexFormat.METADATA))
        val actual = (metadata?.arguments?.firstOrNull() as? IrConst)?.value as? Int
        if (actual == IndexFormat.VERSION) return true
        configuration.messageCollector.report(
            CompilerMessageSeverity.ERROR, IndexFormat.mismatch("compile classpath", actual),
        )
        return false
    }

    val coroutineSuspended by lazy {
        val id = CallableId(FqName("kotlin.coroutines.intrinsics"), Name.identifier("COROUTINE_SUSPENDED"))
        plugin.finderForBuiltins().findProperties(id).singleOrNull()?.owner?.getter?.symbol
            ?: throw RuntimeMismatch("COROUTINE_SUSPENDED")
    }

    val completion by lazy {
        val continuation = find("Continuation", FqName("kotlin.coroutines")) ?: throw RuntimeMismatch("Continuation")
        continuation.symbol.typeWith(plugin.irBuiltIns.anyNType).makeNullable()
    }

    fun runtime(name: String): IrClass = find(name) ?: throw RuntimeMismatch("class $name")

    fun standardType(name: String) = plugin.finderForBuiltins().findClass(ClassId.topLevel(FqName(name)))?.defaultType
        ?: throw RuntimeMismatch("class $name")

    private fun jvmReference(name: String) = requireNotNull(find(name, FqName("kotlin.jvm.internal")))
    val callableReference by lazy { jvmReference("CallableReference") }
    private fun keyConstructor(name: String) = jvmReference(name).constructors.single { it.parameters.size == 3 }.symbol
    private val immutablePropertyKey by lazy { keyConstructor("PropertyReference0Impl") }
    private val mutablePropertyKey by lazy { keyConstructor("MutablePropertyReference0Impl") }
    fun propertyKey(mutable: Boolean) = if (mutable) mutablePropertyKey else immutablePropertyKey

    private val annotationClasses = mutableMapOf<Pair<IrFile, IrClass>, IrClass>()
    fun annotationClass(file: IrFile, annotation: IrClass, create: () -> IrClass): IrClass =
        annotationClasses.getOrPut(file to annotation, create)

    fun generatedAnnotations(): Collection<IrClass> = annotationClasses.values
    val annotationQuotes = mutableListOf<IrCall>()

    private fun jdkUtil(name: String) = requireNotNull(find(name, FqName("java.util")))
    val deepEquals by lazy { method(jdkUtil("Objects"), "deepEquals").symbol }
    val arrayHashes by lazy {
        jdkUtil("Arrays").functions
            .filter { it.name.asString() == "hashCode" && it.dispatchReceiverParameter == null }
            .associate { it.parameters.single().type.classOrFail to it.symbol }
    }
    val joiner by lazy { jdkUtil("StringJoiner") }
    val joinerConstructor by lazy { joiner.constructors.single { it.parameters.size == 3 }.symbol }
    val joinerAdd by lazy { method(joiner, "add").symbol }
    val joinerText by lazy { method(joiner, "toString").symbol }
    val javaTypeName by lazy { method(javaClassGetter.owner.returnType.classOrFail.owner, "getTypeName").symbol }
    val javaCanonicalName by lazy { method(javaClassGetter.owner.returnType.classOrFail.owner, "getCanonicalName").symbol }
    val nonNullText by lazy {
        jdkUtil("Objects").functions.single { it.name.asString() == "toString" && it.parameters.size == 2 }.symbol
    }
    val enumName by lazy {
        requireNotNull(plugin.irBuiltIns.enumClass.owner.properties.single { it.name.asString() == "name" }.getter).symbol
    }
    val integerProperty by lazy {
        requireNotNull(find("Integer", FqName("java.lang"))).functions.single {
            it.name.asString() == "getInteger" && it.parameters.size == 2 && it.parameters.last().type == plugin.irBuiltIns.intType
        }.symbol
    }
    val stringFormat by lazy {
        plugin.finderForBuiltins().findFunctions(CallableId(FqName("kotlin.text"), Name.identifier("format"))).single {
            val parameters = it.owner.parameters
            parameters.size == 2 && parameters.first().type.classOrNull == plugin.irBuiltIns.stringClass &&
                parameters.last().varargElementType != null
        }
    }
    val stringLength by lazy {
        requireNotNull(plugin.irBuiltIns.stringClass.owner.properties.single { it.name.asString() == "length" }.getter)
    }
    private val stringBuilder by lazy { requireNotNull(find("StringBuilder", FqName("java.lang"))) }
    val builderConstructor by lazy { stringBuilder.constructors.single { it.parameters.isEmpty() }.symbol }
    val builderText by lazy { method(stringBuilder, "toString").symbol }
    private fun append(type: IrType) = stringBuilder.functions.single {
        it.name.asString() == "append" && it.parameters.size == 2 &&
            it.parameters.last().type.classOrNull == type.classOrNull && it.returnType.classOrNull == stringBuilder.symbol
    }.symbol
    val appendString by lazy { append(plugin.irBuiltIns.stringType) }
    val appendChar by lazy { append(plugin.irBuiltIns.charType) }
    val arrayConstructor by lazy { plugin.irBuiltIns.arrayClass.owner.constructors.single { it.parameters.size == 2 } }
    val arraySize by lazy {
        requireNotNull(plugin.irBuiltIns.arrayClass.owner.properties.single { it.name.asString() == "size" }.getter)
    }
    val incompleteAnnotation by lazy {
        requireNotNull(find("IncompleteAnnotationException", FqName("java.lang.annotation"))).constructors.single().symbol
    }
    val illegalAccess by lazy {
        requireNotNull(find("IllegalAccessException", FqName("java.lang")))
            .constructors.single { it.parameters.size == 1 }.symbol
    }
    val missingEnumConstant by lazy {
        requireNotNull(find("EnumConstantNotPresentException", FqName("java.lang"))).constructors.single().symbol
    }
    fun jvmFunction(arity: Int): IrClassSymbol {
        val name = if (arity <= 22) "Function$arity" else "FunctionN"
        return find(name, FqName("kotlin.jvm.functions"))?.symbol ?: throw RuntimeMismatch(name)
    }

    val javaClassGetter by lazy {
        val id = CallableId(FqName("kotlin.jvm"), Name.identifier("java"))
        // Kotlin 2.5 also ships an inline, hidden overload for older language levels.
        plugin.finderForBuiltins().findProperties(id).singleOrNull {
            it.owner.getAnnotation(FqName("kotlin.Deprecated")) == null &&
                it.owner.getter?.parameters?.singleOrNull()?.type?.classOrNull == plugin.irBuiltIns.kClassClass
        }?.owner?.getter?.symbol
            ?: throw RuntimeMismatch("KClass.java")
    }
    val typeOf by lazy { plugin.finderForBuiltins().requiredFunction("kotlin.reflect", "typeOf") }
    val nothingType by lazy { method(jvmReference("Reflection"), "nothingType") }
    val arrayList by lazy { requireNotNull(find("ArrayList", FqName("java.util"))) }
    val sizedList by lazy {
        arrayList.constructors.single { it.parameters.singleOrNull()?.type == plugin.irBuiltIns.intType }.symbol
    }
    val appendList by lazy {
        arrayList.functions.single { it.name.asString() == "add" && it.parameters.size == 2 }.symbol
    }
    val emptyList by lazy { plugin.finderForBuiltins().requiredFunction("kotlin.collections", "emptyList") }
    private val listOfNotNull by lazy { listFactory("listOfNotNull", variadic = true) }
    private val singleton by lazy { listFactory("listOf", variadic = false) }
    private val singletonNotNull by lazy { listFactory("listOfNotNull", variadic = false) }

    fun listFactory(size: Int, optional: Boolean) = when (size) {
        0 -> emptyList
        1 -> if (optional) singletonNotNull else singleton
        else -> listOfNotNull
    }

    private fun listFactory(name: String, variadic: Boolean) =
        plugin.finderForBuiltins().findFunctions(CallableId(FqName("kotlin.collections"), Name.identifier(name)))
            .single { symbol ->
                val argument = symbol.owner.parameters.singleOrNull() ?: return@single false
                (argument.varargElementType != null) == variadic
            }

    val argumentSlots by lazy {
        val types = plugin.irBuiltIns
        types.arrayClass.typeWithArguments(listOf(makeTypeProjection(types.anyNType, Variance.OUT_VARIANCE)))
    }

    fun metadataMethod(sink: IrValueParameter, name: String) = links(sink.parent).index.metadata(name)

    val arrayGet by lazy { method(plugin.irBuiltIns.arrayClass.owner, "get") }

    val liteAvailable by lazy {
        val id = CallableId(FqName(LITE_BRIDGE), Name.identifier("liteClass"))
        plugin.finderForBuiltins().findFunctions(id).singleOrNull() != null
    }

    fun method(owner: IrClass, name: String) = methods.getOrPut(owner to name) {
        owner.functions.singleOrNull { it.name.asString() == name }
            ?: throw RuntimeMismatch("method ${owner.name}.$name")
    }

    fun callable(owner: IrClass, signature: Signature): IrSimpleFunction = when (signature.form) {
        Form.FUNCTION -> method(owner, signature.name).also {
            check(it.parameters.size == signature.parameters.size + 1)
        }
        Form.GET -> getters.getOrPut(owner to signature.name) {
            requireNotNull(owner.properties.single { it.name.asString() == signature.name }.getter)
        }
        Form.SET -> error("Unregistered callable setter ${signature.name}")
    }
}

internal fun IrBuilderWithScope.enumValue(type: IrType, entry: Enum<*>): IrGetEnumValueImpl {
    val symbol = type.classOrNull?.owner?.declarations?.filterIsInstance<IrEnumEntry>()
        ?.singleOrNull { it.name.asString() == entry.name }?.symbol
        ?: throw RuntimeMismatch("enum entry ${entry::class.simpleName}.${entry.name}")
    return IrGetEnumValueImpl(startOffset, endOffset, type.makeNotNull(), symbol)
}
