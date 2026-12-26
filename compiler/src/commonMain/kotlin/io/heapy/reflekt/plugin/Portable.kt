package io.heapy.reflekt.plugin

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.MessageCollectorAccess
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private const val PACKAGE = "io.heapy.reflekt.portable"

internal class Portable(private val configuration: CompilerConfiguration) : IrGenerationExtension {
    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        moduleFragment.transformChildren(PortableLowering(pluginContext, configuration), null)
    }
}

private class PortableLowering(private val plugin: IrPluginContext, private val configuration: CompilerConfiguration) : IrElementTransformerVoidWithContext() {
    private val builtins = plugin.irBuiltIns
    private fun helper(name: String) = plugin.finderForBuiltins()
        .findFunctions(CallableId(FqName(PACKAGE), Name.identifier(name))).single()
    private val catalog by lazy { helper("generatedCatalog") }
    private val selection by lazy { helper("generatedSelection") }
    private val entry by lazy { helper("generatedEntry") }

    @OptIn(MessageCollectorAccess::class)
    override fun visitCall(expression: IrCall): IrExpression {
        val operation = expression.symbol.owner.fqNameWhenAvailable?.asString()
        val literalQuery = operation == "$PACKAGE.Catalog.subtypesOf" || operation == "$PACKAGE.Catalog.annotatedWith"
        val source = if (literalQuery) expression.arguments.firstOrNull() as? IrCall else expression
        val filter = if (literalQuery) ((expression.arguments.lastOrNull() as? IrClassReference)?.symbol as? IrClassSymbol)?.owner else null
        if (source?.symbol?.owner?.fqNameWhenAvailable?.asString() != "$PACKAGE.catalogOf" ||
            (literalQuery && filter == null)) return super.visitCall(expression)
        val elements = (source.arguments.singleOrNull() as? IrVararg)?.elements.orEmpty()
        val roots = elements.mapNotNull { ((it as? IrClassReference)?.symbol as? IrClassSymbol)?.owner }
        if (roots.size != elements.size || roots.any { it.fqNameWhenAvailable == null }) {
            val file = currentFile.fileEntry
            configuration.messageCollector.report(
                CompilerMessageSeverity.ERROR, "Reflekt portable catalogOf requires named class literals",
                CompilerMessageLocation.create(file.name, file.getLineNumber(expression.startOffset) + 1,
                    file.getColumnNumber(expression.startOffset) + 1, null),
            )
            return expression
        }
        val builder = DeclarationIrBuilder(plugin, currentScope!!.scope.scopeOwnerSymbol, expression.startOffset, expression.endOffset)
        return with(builder) {
            if (filter != null) plugin.recordLookup(filter, currentFile)
            val entries = roots.distinct().mapNotNull { root ->
                val parents = ancestors(root)
                val annotations = root.annotations.map { it.classSymbol.owner }.distinct()
                val keep = when (operation) {
                    "$PACKAGE.Catalog.subtypesOf" -> filter in parents && root != filter
                    "$PACKAGE.Catalog.annotatedWith" -> filter in annotations
                    else -> true
                }
                if (keep) describe(root, parents, annotations) else null
            }
            irCall(if (literalQuery) selection else catalog).apply {
                arguments[0] = irVararg(entry.owner.returnType, entries)
            }
        }
    }

    private fun ancestors(root: IrClass): Set<IrClass> {
        val parents = linkedSetOf<IrClass>()
        fun collect(type: IrClass) {
            plugin.recordLookup(type, currentFile)
            type.superTypes.mapNotNull { it.classOrNull?.owner }.forEach { if (parents.add(it)) collect(it) }
        }
        collect(root)
        if (root.symbol != builtins.anyClass) parents += builtins.anyClass.owner
        return parents
    }

    private fun IrBuilderWithScope.describe(root: IrClass, parents: Set<IrClass>, annotations: List<IrClass>): IrExpression {
        val tokenType = builtins.kClassClass.starProjectedType
        fun literal(type: IrClass) = IrClassReferenceImpl(startOffset, endOffset, tokenType, type.symbol, type.symbol.starProjectedType)
        val singleton = root.kind == ClassKind.OBJECT
        val constructor = root.constructors.singleOrNull { candidate ->
            candidate.visibility == DescriptorVisibilities.PUBLIC && candidate.parameters.all { it.defaultValue != null }
        }
        val factory = when {
            singleton -> supplier { irGetObjectValue(root.defaultType, root.symbol) }
            constructor != null && root.kind == ClassKind.CLASS && root.typeParameters.isEmpty() && !root.isInner &&
                root.modality in setOf(Modality.OPEN, Modality.FINAL) -> supplier { irCallConstructor(constructor.symbol, emptyList()) }
            else -> irNull(entry.owner.parameters.last().type)
        }
        return irCall(entry).apply {
            arguments[0] = literal(root)
            arguments[1] = irString(requireNotNull(root.fqNameWhenAvailable).asString())
            arguments[2] = irVararg(tokenType, parents.map(::literal))
            arguments[3] = irVararg(tokenType, annotations.map(::literal))
            arguments[4] = irBoolean(root.isData)
            arguments[5] = irBoolean(singleton)
            arguments[6] = factory
        }
    }

    private fun IrBuilderWithScope.supplier(create: IrBuilderWithScope.() -> IrExpression): IrExpression {
        val enclosing = requireNotNull(currentDeclarationParent)
        val fn = plugin.irFactory.buildFun {
            name = Name.special("<anonymous>")
            returnType = builtins.anyType
            visibility = DescriptorVisibilities.LOCAL
            origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
        }.apply {
            parent = enclosing
            body = DeclarationIrBuilder(plugin, symbol).irBlockBody { +irReturn(create()) }
        }
        return IrFunctionExpressionImpl(startOffset, endOffset, builtins.functionN(0).typeWith(builtins.anyType),
            fn, IrStatementOrigin.LAMBDA)
    }
}
