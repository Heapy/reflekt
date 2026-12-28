package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.TypeAnalyzer
import io.heapy.reflekt.plugin.analysis.hasExtensionType
import io.heapy.reflekt.plugin.analysis.supportsCallableIndex
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

internal class ParentGenerator(
    private val plugin: IrPluginContext, private val symbols: CompilerSymbols, private val hierarchy: TypeAnalyzer,
) {
    private val linkedSuperclasses by lazy { symbols.function("io.heapy.reflekt.types", "linkedSuperclasses") }
    private val linkedSupertypes by lazy { symbols.function("io.heapy.reflekt.types", "linkedSupertypes") }

    fun lower(
        builder: IrBuilderWithScope, parent: IrDeclarationParent, owner: IrClass, operation: ClassOperation,
        generic: ((IrType) -> IrExpression?)?,
    ): IrExpression? {
        val classes = operation == ClassOperation.SUPERCLASSES || operation == ClassOperation.ALL_SUPERCLASSES
        val all = operation == ClassOperation.ALL_SUPERCLASSES || operation == ClassOperation.ALL_SUPERTYPES
        val edges = if (classes) erased(owner, all) else typed(owner, generic != null)
        if (edges == null) return null
        // The direct Any edge answers both transitive queries.
        if (all && edges.singleOrNull()?.isAny() == true) return null
        if (!classes && all) return builder.branches(parent, owner, edges, false, generic)
        return builder.rows(parent, owner, edges, classes, generic)
    }

    /** Unindexed owners have no runtime record. Supply their direct edges and compiled fallback branches. */
    fun live(
        builder: IrBuilderWithScope, parent: IrDeclarationParent, owner: IrClass, operation: ClassOperation,
    ): IrExpression? {
        val classes = operation == ClassOperation.ALL_SUPERCLASSES
        val direct = typed(owner, false)
        if (direct?.singleOrNull()?.isAny() == true) return builder.rows(parent, owner, direct, classes, null)
        val typed = direct?.let { builder.branches(parent, owner, it, false, null) }
        val compiled = typed ?: if (classes) {
            builder.branches(parent, owner, erased(owner, false) ?: return null, true, null)
        } else null
        return builder.irCall(if (classes) linkedSuperclasses else linkedSupertypes).apply {
            arguments[0] = compiled ?: return null
        }
    }

    private fun erased(owner: IrClass, all: Boolean) = hierarchy.relatedClasses(
        owner, if (all) ClassOperation.ALL_SUPERCLASSES else ClassOperation.SUPERCLASSES,
    )?.map { it.symbol.starProjectedType }

    private fun typed(owner: IrClass, generic: Boolean): Collection<IrType>? {
        if (owner.isInner && !owner.supportsCallableIndex() || !generic && owner.typeParameters.isNotEmpty()) return null
        return hierarchy.supertypes(owner, ClassOperation.SUPERTYPES)
    }

    private fun IrBuilderWithScope.branches(
        parent: IrDeclarationParent, owner: IrClass, direct: Collection<IrType>, erased: Boolean,
        generic: ((IrType) -> IrExpression?)?,
    ): IrExpression? {
        val paths = hierarchy.branches(direct, erased) ?: return null
        val element = plugin.irBuiltIns.listClass.typeWith(symbols.typeOf.owner.returnType)
        return irBlock(resultType = plugin.irBuiltIns.listClass.typeWith(element)) {
            // Direct signatures are required. A missing type argument must fail before any optional lookup.
            val roots = paths.map { irTemporary(typeToken(parent, owner, it.first(), generic) ?: return null) }
            val shared = mutableMapOf<IrType, IrVariable>()
            val values = paths.mapIndexed { i, branch ->
                rows(parent, owner, branch, false, generic, roots[i]) { type, value ->
                    if (type.hasExtensionType()) value else irGet(shared.getOrPut(type) { irTemporary(value) })
                } ?: return null
            }
            +literalList(plugin, symbols, element, values)
        }
    }

    // An excluded class has no provider. Use the same token emitter as the directory.
    private fun IrBuilderWithScope.markedEdge(
        parent: IrDeclarationParent, owner: IrClass, type: IrType,
    ): IrExpression? {
        val target = symbols.function("io.heapy.reflekt.metadata", "declaredParent")
        var emitted = false
        val factory = lambda(plugin, parent, symbols.metadataBuilder.defaultType, target.owner.returnType) { _, sink ->
            val edge = GenericTokens(symbols, this, sink, owner).token(type) ?: return@lambda
            +irReturn(edge)
            emitted = true
        }
        if (!emitted) return null
        return irCall(target).apply {
            arguments[0] = ownerToken(owner)
            arguments[1] = factory
        }
    }

    private fun IrBuilderWithScope.typeToken(
        parent: IrDeclarationParent, owner: IrClass, type: IrType, generic: ((IrType) -> IrExpression?)?,
    ): IrExpression? = when {
        generic != null -> generic(type)
        type.hasExtensionType() -> markedEdge(parent, owner, type)
        else -> irCall(symbols.typeOf).apply { typeArguments[0] = type }
    }

    private fun IrBuilderWithScope.rows(
        parent: IrDeclarationParent, owner: IrClass, types: Collection<IrType>, classes: Boolean,
        generic: ((IrType) -> IrExpression?)?, root: IrVariable? = null,
        guard: ((IrType, IrExpression) -> IrExpression)? = null,
    ): IrExpression? {
        val builtins = plugin.irBuiltIns
        val element = if (classes) builtins.kClassClass.starProjectedType else symbols.typeOf.owner.returnType
        var guarded = false
        val rows = types.mapIndexed { i, type ->
            if (i == 0 && root != null) return@mapIndexed irGet(root)
            val ancestor = type.classOrNull?.owner ?: return null
            val value = if (classes) ownerToken(ancestor) else typeToken(parent, owner, type, generic) ?: return null
            // A replacement JAR can remove a transitive ancestor altogether. It must not
            // prevent reading the direct edges or an unrelated branch without an index.
            if (ancestor.symbol == builtins.anyClass || owner.superTypes.any { it.classOrNull == ancestor.symbol } ||
                !ancestor.mayBeMissing(parent)) value
            else {
                guarded = true
                val optional = isolate(symbols, parent, ancestor, value, irNull(element.makeNullable()))
                guard?.invoke(type, optional) ?: optional
            }
        }
        return literalList(plugin, symbols, element, rows, guarded)
    }
}
