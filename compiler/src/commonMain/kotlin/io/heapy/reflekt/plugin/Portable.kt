package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.analysis.ancestry
import io.heapy.reflekt.plugin.generation.supplier
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.MessageCollectorAccess
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.platform.jvm.isJvm

internal const val PORTABLE_PACKAGE = "io.heapy.reflekt.portable"

@OptIn(MessageCollectorAccess::class)
internal fun CompilerConfiguration.reportPortable(
    source: IrFile, offset: Int, message: String, severity: CompilerMessageSeverity = CompilerMessageSeverity.ERROR,
) {
    val file = source.fileEntry
    messageCollector.report(severity, message, CompilerMessageLocation.create(
        file.name, file.getLineNumber(offset) + 1, file.getColumnNumber(offset) + 1, null,
    ))
}

internal class Portable(private val configuration: CompilerConfiguration) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        PortableLowering(pluginContext, configuration).lower(moduleFragment)
    }
}

private class PortableLowering(private val plugin: IrPluginContext, private val configuration: CompilerConfiguration) : IrElementTransformerVoidWithContext() {
    private val builtins = plugin.irBuiltIns
    private val symbols = CompilerSymbols(plugin)
    private fun helper(name: String) = symbols.function(PORTABLE_PACKAGE, name)
    private val catalog by lazy { helper("generatedCatalog") }
    private val selection by lazy { helper("generatedSelection") }
    private val entry by lazy { helper("generatedEntry") }
    private val tokens = if (plugin.platform.isJvm()) PortableJvmTokens(plugin, symbols, configuration) else null

    fun lower(module: IrModuleFragment) {
        if (tokens != null) module.files.forEach(tokens::publish)
        module.transformChildren(this, null)
    }

    override fun visitCall(expression: IrCall): IrExpression {
        val operation = expression.symbol.owner.fqNameWhenAvailable?.asString()
        val literalQuery = operation == "$PORTABLE_PACKAGE.Catalog.subtypesOf" || operation == "$PORTABLE_PACKAGE.Catalog.annotatedWith"
        val source = if (literalQuery) expression.arguments.firstOrNull() as? IrCall else expression
        val filter = if (literalQuery) ((expression.arguments.lastOrNull() as? IrClassReference)?.symbol as? IrClassSymbol)?.owner else null
        if (source?.symbol?.owner?.fqNameWhenAvailable?.asString() != "$PORTABLE_PACKAGE.catalogOf" ||
            (literalQuery && filter == null)) return super.visitCall(expression)
        val elements = (source.arguments.singleOrNull() as? IrVararg)?.elements.orEmpty()
        val roots = elements.map { argument ->
            val root = ((argument as? IrClassReference)?.symbol as? IrClassSymbol)?.owner
            if (root == null || root.isLocal || root.fqNameWhenAvailable == null) {
                val offset = argument.startOffset.takeIf { it >= 0 } ?: source.startOffset
                val reason = if (root == null) "named class literals" else "a globally named class. ${root.name} has no stable qualified name"
                configuration.reportPortable(currentFile, offset, "Reflekt portable catalogOf requires $reason")
                return expression
            }
            root
        }
        val builder = DeclarationIrBuilder(plugin, currentScope!!.scope.scopeOwnerSymbol, expression.startOffset, expression.endOffset)
        return with(builder) {
            if (filter != null) plugin.recordLookup(filter, currentFile)
            val entries = roots.distinct().mapNotNull { root -> describeIfSelected(root, operation, filter) }
            irCall(if (literalQuery) selection else catalog).apply {
                arguments[0] = irVararg(entry.owner.returnType, entries)
            }
        }
    }

    private fun IrBuilderWithScope.describeIfSelected(root: IrClass, operation: String?, filter: IrClass?): IrExpression? {
        val parents = plugin.ancestry(root, currentFile) - root
        val saved = tokens?.savedAnnotations(root)
        val annotations = root.annotations.map { it.classSymbol.owner }.distinct()
        val keep = when (operation) {
            "$PORTABLE_PACKAGE.Catalog.subtypesOf" -> matchesSubtype(root, parents, requireNotNull(filter))
            "$PORTABLE_PACKAGE.Catalog.annotatedWith" -> saved?.any { it == filter?.classId } ?: (filter in annotations)
            else -> true
        }
        if (!keep) return null
        if (saved == null) return describe(root, parents, annotations)
        val finder = plugin.finderForSource(currentFile)
        val restored = saved.map { id ->
            finder.findClass(id)?.owner ?: run {
                configuration.reportPortable(currentFile, startOffset,
                    "Reflekt portable catalogOf cannot resolve ${id.asSingleFqName()} on ${root.fqNameWhenAvailable}")
                return null
            }
        }
        return describe(root, parents, restored)
    }

    private fun matchesSubtype(root: IrClass, parents: Set<IrClass>, base: IrClass): Boolean {
        if (!plugin.platform.isJvm()) return root !== base && base in parents
        // Stored catalogs compare KClass tokens. List and MutableList share one JVM class.
        fun IrClass.jvmId() = classId?.let { JavaToKotlinClassMap.mapKotlinToJava(it.asSingleFqName().toUnsafe()) ?: it }
        val wanted = base.jvmId() ?: return false
        return root.jvmId() != wanted && parents.any { it.jvmId() == wanted }
    }

    private fun IrBuilderWithScope.describe(root: IrClass, parents: Set<IrClass>, annotations: List<IrClass>): IrExpression {
        val tokenType = builtins.kClassClass.starProjectedType
        fun token(type: IrClass) = tokens?.read(this, currentFile, root, type) ?: portableLiteral(type)
        val singleton = root.kind == ClassKind.OBJECT
        val constructor = root.constructors.singleOrNull { candidate ->
            candidate.visibility == DescriptorVisibilities.PUBLIC && candidate.parameters.all { it.defaultValue != null }
        }
        val parent = requireNotNull(currentDeclarationParent)
        val factory = when {
            singleton -> supplier(plugin, parent) { irGetObjectValue(root.defaultType, root.symbol) }
            constructor != null && root.kind == ClassKind.CLASS && root.typeParameters.isEmpty() && !root.isInner &&
                root.modality in setOf(Modality.OPEN, Modality.FINAL) -> supplier(plugin, parent) { irCallConstructor(constructor.symbol, emptyList()) }
            else -> irNull(entry.owner.parameters.last().type)
        }
        return irCall(entry).apply {
            arguments[0] = portableLiteral(root)
            arguments[1] = irString(requireNotNull(root.fqNameWhenAvailable).asString())
            arguments[2] = irVararg(tokenType, parents.map(::token))
            arguments[3] = irVararg(tokenType, annotations.map(::token))
            arguments[4] = irBoolean(root.isData)
            arguments[5] = irBoolean(singleton)
            arguments[6] = factory
        }
    }
}

internal fun IrBuilderWithScope.portableLiteral(type: IrClass) = IrClassReferenceImpl(
    startOffset, endOffset, context.irBuiltIns.kClassClass.starProjectedType, type.symbol, type.symbol.starProjectedType,
)
