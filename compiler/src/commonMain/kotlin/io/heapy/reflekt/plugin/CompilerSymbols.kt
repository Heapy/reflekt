package io.heapy.reflekt.plugin

import io.heapy.reflekt.contract.IndexFormat
import io.heapy.reflekt.plugin.recognition.Form
import io.heapy.reflekt.plugin.recognition.Signature
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.MessageCollectorAccess
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrEnumEntry
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.impl.IrGetEnumValueImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.util.properties
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

internal const val LITE_BRIDGE = "io.heapy.reflekt.lite"
internal val bridgePackages = listOf(
    IndexFormat.NAMESPACE, "io.heapy.reflekt.invocation", "io.heapy.reflekt.resolution",
    "io.heapy.reflekt.runtime", LITE_BRIDGE,
)

/** Symbols belong to a single IR generation. Never share them between compiler invocations. */
internal class CompilerSymbols(private val plugin: IrPluginContext) {
    private val helpers = mutableMapOf<String, IrSimpleFunctionSymbol>()
    private val functions = mutableMapOf<CallableId, IrSimpleFunctionSymbol>()
    private val methods = mutableMapOf<Pair<IrClass, String>, IrSimpleFunction>()
    private val getters = mutableMapOf<Pair<IrClass, String>, IrSimpleFunction>()
    private val namespace = FqName(IndexFormat.NAMESPACE)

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

    fun runtime(name: String): IrClass = requireNotNull(find(name)) { "Missing Reflekt class $name" }

    val typeOf by lazy { function("kotlin.reflect", "typeOf") }
    val mutableCollectionType by lazy {
        method(requireNotNull(find("Reflection", FqName("kotlin.jvm.internal"))), "mutableCollectionType")
    }
    val emptyList by lazy { function("kotlin.collections", "emptyList") }
    val listOf by lazy { varargList("listOf") }
    val listOfNotNull by lazy { varargList("listOfNotNull") }
    val unavailable by lazy { helper("unavailableDeclaration") }

    private fun varargList(name: String) =
        plugin.finderForBuiltins().findFunctions(CallableId(FqName("kotlin.collections"), Name.identifier(name)))
            .single { it.owner.parameters.singleOrNull()?.varargElementType != null }

    val metadataBuilder by lazy { requireNotNull(find("MetadataBuilder", FqName("io.heapy.reflekt.metadata"))) }
    fun metadataMethod(name: String) = method(metadataBuilder, name)

    val arrayGet by lazy { method(plugin.irBuiltIns.arrayClass.owner, "get") }

    val liteAvailable by lazy {
        val id = CallableId(FqName(LITE_BRIDGE), Name.identifier("liteClass"))
        plugin.finderForBuiltins().findFunctions(id).singleOrNull() != null
    }

    fun helper(name: String): IrSimpleFunctionSymbol = helpers.getOrPut(name) {
        val finder = plugin.finderForBuiltins()
        val identifier = Name.identifier(name)
        requireNotNull(bridgePackages.flatMap { pkg ->
            finder.findFunctions(CallableId(FqName(pkg), identifier))
        }.singleOrNull()) { "Missing or ambiguous Reflekt helper $name" }
    }

    fun function(pkg: String, name: String): IrSimpleFunctionSymbol {
        val id = CallableId(FqName(pkg), Name.identifier(name))
        return functions.getOrPut(id) {
            requireNotNull(plugin.finderForBuiltins().findFunctions(id).singleOrNull()) {
                "Missing or ambiguous compiler dependency $id. Align the Reflekt compiler and runtime artifacts."
            }
        }
    }

    fun method(owner: IrClass, name: String) = methods.getOrPut(owner to name) {
        requireNotNull(owner.functions.singleOrNull { it.name.asString() == name }) {
            "Missing or ambiguous method ${owner.name}.$name in the compiler contract"
        }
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
    val symbol = requireNotNull(type.classOrNull).owner.declarations.filterIsInstance<IrEnumEntry>()
        .single { it.name.asString() == entry.name }.symbol
    return IrGetEnumValueImpl(startOffset, endOffset, type.makeNotNull(), symbol)
}
