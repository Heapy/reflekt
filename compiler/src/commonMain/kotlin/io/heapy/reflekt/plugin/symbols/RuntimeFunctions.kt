package io.heapy.reflekt.plugin.symbols

import io.heapy.reflekt.plugin.recognition.Rule
import org.jetbrains.kotlin.backend.common.extensions.DeclarationFinder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.impl.makeTypeProjection
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.types.Variance

internal const val PORTABLE_PACKAGE = "io.heapy.reflekt.portable"
private const val TYPES_PACKAGE = "io.heapy.reflekt.types"

internal fun IrSimpleFunction.isRuntimeVisible(): Boolean =
    visibility == DescriptorVisibilities.PUBLIC ||
        visibility == DescriptorVisibilities.INTERNAL && hasAnnotation(FqName("kotlin.PublishedApi"))

/** Check the runtime contract before constructing calls. Each lowering resolves only the helpers it uses. */
internal class RuntimeFunctions(
    private val symbols: CompilerSymbols, private val builtins: IrBuiltIns, private val finder: DeclarationFinder,
) {
    private val adapters = mutableMapOf<IrSimpleFunction, IrSimpleFunctionSymbol>()

    // Even a missing adapter is a dependency of each file whose Lite calls we leave unchanged.
    val liteAvailable by lazy {
        val marker = CallableId(FqName(LITE_BRIDGE), Name.identifier("liteClass"))
        when (finder.findFunctions(marker).count()) {
            0 -> false
            1 -> true
            else -> throw RuntimeMismatch("helper liteClass")
        }
    }

    fun adapter(operation: IrSimpleFunction, rule: Rule.Helper) = adapters.getOrPut(operation) {
        finder.requiredHelper(rule.function).also {
            if (!it.owner.acceptsAdapterCall(operation, rule.arguments))
                throw RuntimeMismatch("helper ${rule.function}", "Incompatible")
        }
    }

    private val token by lazy { builtins.kClassClass.starProjectedType }
    private val type get() = symbols.typeOf.owner.returnType
    private fun list(element: IrType) = builtins.listClass.typeWith(element)
    private fun array(element: IrType) =
        builtins.arrayClass.typeWithArguments(listOf(makeTypeProjection(element, Variance.OUT_VARIANCE)))

    val superclasses by lazy { link(TYPES_PACKAGE, "linkedSuperclasses", list(token), list(list(type))) }
    val supertypes by lazy { link(TYPES_PACKAGE, "linkedSupertypes", list(type), list(list(type))) }
    val declaredParent by lazy {
        val create = builtins.functionN(1).typeWith(index.builder.symbol.defaultType, type)
        link("io.heapy.reflekt.metadata", "declaredParent", type, token, create)
    }

    private fun requiredClass(name: String) = finder.findClass(ClassId.topLevel(FqName(name)))
        ?: throw RuntimeMismatch("class $name")

    val pairInvoker by lazy { finder.slotInvoker(builtins, "Pair", 2) }
    val tripleInvoker by lazy { finder.slotInvoker(builtins, "Triple", 3) }
    val index by lazy { IndexMethods(symbols, builtins, finder) }

    private val conversions = mutableMapOf<String, IrSimpleFunctionSymbol>()
    fun conversion(name: String, result: IrType) = conversions.getOrPut(name) {
        helper(name, result.classOrFail.defaultType, builtins.anyNType)
    }

    val omitted by lazy { helper("isOmitted", builtins.booleanType, builtins.anyNType) }
    val inherited by lazy {
        helper("callInherited", builtins.anyNType, builtins.kFunctionClass.starProjectedType,
            array(builtins.anyNType), symbols.completion)
    }
    val prepareConstruction by lazy {
        helper("prepareConstruction", builtins.unitType, symbols.javaClassGetter.owner.returnType.classOrFail.starProjectedType)
    }
    val rejectPrimitive by lazy { helper("rejectPrimitive", builtins.nothingType, builtins.anyNType) }
    val constructionFailure by lazy { helper("constructionFailure", builtins.throwableType, builtins.throwableType) }
    val invocationFailure by lazy {
        helper("invocationFailure", builtins.throwableType, builtins.throwableType, token.makeNullable())
    }
    val sharedFunction by lazy {
        helper("sharedFunctionReference", builtins.kFunctionClass.starProjectedType, token,
            builtins.stringType, builtins.stringType, builtins.intType)
    }
    val sharedProperty by lazy {
        helper("sharedProperty", builtins.kProperty1Class.starProjectedType, token,
            builtins.stringType, builtins.stringType, builtins.functionN(1).symbol.starProjectedType)
    }
    val registerInherited by lazy {
        helper("registerInherited", builtins.unitType, index.builder.symbol.defaultType,
            builtins.stringType, type, builtins.intType)
    }
    val unavailable by lazy {
        helper("unavailableDeclaration", builtins.unitType,
            requiredClass("java.lang.NoClassDefFoundError").defaultType, builtins.stringType)
    }
    val fallback by lazy {
        helper("fallback", requiredClass("io.heapy.reflekt.platform.PlatformFallback").defaultType,
            requiredClass("kotlin.reflect.KClassifier").defaultType)
    }
    val annotationDefaults by lazy {
        helper("annotationDefaults", builtins.functionN(1).typeWith(builtins.stringType, builtins.anyNType).makeNullable(), token)
    }
    val orderedAnnotationDefaults by lazy {
        val reader = builtins.functionN(1).typeWith(builtins.stringType, builtins.anyNType)
        helper("orderedAnnotationDefaults", reader, token, reader)
    }

    private val operation by lazy { requiredClass("io.heapy.reflekt.model.ClassOperation").defaultType }
    private val callable by lazy { builtins.kCallableClass.starProjectedType }
    val classValue by lazy { helper("indexedClassValue", builtins.anyNType, token, operation) }
    val prepareClassQuery by lazy {
        link("io.heapy.reflekt.index", "prepareClassQuery", builtins.unitType, token, operation, builtins.intType)
    }
    val classFlag by lazy { helper("indexedClassFlag", builtins.booleanType, token, builtins.intType) }
    val singleMember by lazy { helper("indexedSingleMember", callable, token, builtins.stringType) }
    val singleConstructor by lazy { helper("indexedSingleConstructor", builtins.kFunctionClass.starProjectedType, token) }
    val memberTarget by lazy { helper("indexedMemberTarget", callable, token, builtins.stringType) }
    val constructorTarget by lazy { helper("indexedConstructorTarget", callable, token) }
    val liteMember by lazy {
        helper("liteSingleMember", requiredClass("kotlinx.reflect.lite.KCallable").starProjectedType,
            requiredClass("kotlinx.reflect.lite.KClass").starProjectedType, builtins.stringType)
    }
    val unindexedMembers by lazy {
        helper("unindexedMembers", builtins.collectionClass.starProjectedType.makeNullable(), token, operation)
    }
    val constructorOwner by lazy {
        helper("linkedConstructorOwner", requiredClass("io.heapy.reflekt.index.TypeEntry").defaultType.makeNullable(), token)
    }
    val resolveCallable by lazy { resolver("indexedCallable", builtins.kCallableClass) }
    val resolveFunction by lazy { resolver("indexedFunction", builtins.kFunctionClass) }

    private fun resolver(name: String, kind: IrClassSymbol): IrSimpleFunctionSymbol {
        val symbol = finder.requiredHelper(name)
        val variable = symbol.owner.typeParameters.singleOrNull()
        if (variable == null || variable.isReified || variable.superTypes.singleOrNull() != builtins.anyNType)
            throw RuntimeMismatch("helper $name", "Incompatible")
        val type = kind.typeWith(variable.symbol.defaultType)
        return symbol.checked("helper $name", type, arrayOf(type))
    }

    private val entryType by lazy { requiredClass("$PORTABLE_PACKAGE.Entry").defaultType }
    val catalog by lazy { link(PORTABLE_PACKAGE, "generatedCatalog", requiredClass("$PORTABLE_PACKAGE.Catalog").defaultType, array(entryType)) }
    val selection by lazy { link(PORTABLE_PACKAGE, "generatedSelection", list(entryType), array(entryType)) }
    val entry by lazy {
        val tokens = array(token)
        val factory = builtins.functionN(0).typeWith(builtins.anyType).makeNullable()
        link(PORTABLE_PACKAGE, "generatedEntry", entryType, token, builtins.stringType, tokens, tokens,
            builtins.booleanType, builtins.booleanType, factory)
    }
    val jvmAncestor by lazy { link(PORTABLE_PACKAGE, "generatedJvmAncestor", token, token, builtins.intType) }
    val jvmToken by lazy { link(PORTABLE_PACKAGE, "generatedJvmToken", token, builtins.stringType, reifiedOwner = true) }

    private fun link(
        pkg: String, name: String, result: IrType, vararg inputs: IrType, reifiedOwner: Boolean = false,
    ): IrSimpleFunctionSymbol {
        val symbol = finder.requiredFunction(pkg, name)
        val function = symbol.owner
        val generics = if (reifiedOwner) function.isInline && function.typeParameters.singleOrNull()?.isReified == true
            else function.typeParameters.isEmpty()
        if (!generics) throw RuntimeMismatch("function $pkg.$name", "Incompatible")
        return symbol.checked("function $pkg.$name", result, inputs)
    }

    private fun helper(name: String, result: IrType, vararg inputs: IrType): IrSimpleFunctionSymbol {
        val symbol = finder.requiredHelper(name)
        if (symbol.owner.typeParameters.isNotEmpty()) throw RuntimeMismatch("helper $name", "Incompatible")
        return symbol.checked("helper $name", result, inputs)
    }

    private fun IrSimpleFunctionSymbol.checked(
        description: String, result: IrType, inputs: Array<out IrType>,
    ): IrSimpleFunctionSymbol {
        val function = owner
        val parameters = function.parameters
        if (!function.isRuntimeVisible() || function.isSuspend || function.returnType != result ||
            parameters.size != inputs.size || parameters.indices.any {
                parameters[it].kind != IrParameterKind.Regular || parameters[it].type != inputs[it]
            }) throw RuntimeMismatch(description, "Incompatible")
        return this
    }
}
