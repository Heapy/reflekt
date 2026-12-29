package io.heapy.reflekt.plugin.symbols

import io.heapy.reflekt.plugin.recognition.Rule
import org.jetbrains.kotlin.backend.common.extensions.DeclarationFinder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrBuiltIns
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.types.impl.makeTypeProjection
import org.jetbrains.kotlin.ir.util.hasAnnotation
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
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
        val create = builtins.functionN(1).typeWith(symbols.metadataBuilder.symbol.defaultType, type)
        link("io.heapy.reflekt.metadata", "declaredParent", type, token, create)
    }

    private fun portable(name: String) = finder.findClass(ClassId.topLevel(FqName("$PORTABLE_PACKAGE.$name")))?.defaultType
        ?: throw RuntimeMismatch("class $PORTABLE_PACKAGE.$name")
    private val entryType by lazy { portable("Entry") }
    val catalog by lazy { link(PORTABLE_PACKAGE, "generatedCatalog", portable("Catalog"), array(entryType)) }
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
        val parameters = function.parameters
        if (!function.isRuntimeVisible() || !generics || function.isSuspend || function.returnType != result ||
            parameters.size != inputs.size || parameters.indices.any {
                parameters[it].kind != IrParameterKind.Regular || parameters[it].type != inputs[it]
            }) throw RuntimeMismatch("function $pkg.$name", "Incompatible")
        return symbol
    }
}
