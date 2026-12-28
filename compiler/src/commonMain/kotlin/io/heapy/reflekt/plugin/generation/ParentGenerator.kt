package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.symbols.CompilerSymbols
import io.heapy.reflekt.plugin.analysis.TypeAnalyzer
import io.heapy.reflekt.plugin.analysis.hasExtensionType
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
        val edges = if (classes) erased(owner, all) else typed(owner, all, generic != null)
        return builder.rows(parent, owner, edges ?: return null, classes, generic)
    }

    /** Unindexed owners have no runtime record. Supply their direct edges and compiled fallback branches. */
    fun live(
        builder: IrBuilderWithScope, parent: IrDeclarationParent, owner: IrClass, operation: ClassOperation,
    ): IrExpression? {
        val classes = operation == ClassOperation.ALL_SUPERCLASSES
        fun edges(all: Boolean): IrExpression? {
            val types = typed(owner, all, false) ?: if (classes) erased(owner, all) else null
            return builder.rows(parent, owner, types ?: return null, false, null)
        }
        val direct = edges(false) ?: return null
        val compiled = edges(true) ?: return null
        return builder.irCall(if (classes) linkedSuperclasses else linkedSupertypes).apply {
            arguments[0] = direct
            arguments[1] = compiled
        }
    }

    private fun erased(owner: IrClass, all: Boolean) = hierarchy.relatedClasses(
        owner, if (all) ClassOperation.ALL_SUPERCLASSES else ClassOperation.SUPERCLASSES,
    )?.map { it.symbol.starProjectedType }

    private fun typed(owner: IrClass, all: Boolean, generic: Boolean): Collection<IrType>? {
        if (owner.isInner || (!generic && owner.typeParameters.isNotEmpty())) return null
        return hierarchy.supertypes(owner, if (all) ClassOperation.ALL_SUPERTYPES else ClassOperation.SUPERTYPES)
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

    private fun IrBuilderWithScope.rows(
        parent: IrDeclarationParent, owner: IrClass, types: Collection<IrType>, classes: Boolean,
        generic: ((IrType) -> IrExpression?)?,
    ): IrExpression? {
        val builtins = plugin.irBuiltIns
        val element = if (classes) builtins.kClassClass.starProjectedType else symbols.typeOf.owner.returnType
        var guarded = false
        val rows = types.map { type ->
            val ancestor = type.classOrNull?.owner ?: return null
            val value = when {
                classes -> ownerToken(ancestor)
                generic != null -> generic(type) ?: return null
                type.hasExtensionType() -> markedEdge(parent, owner, type) ?: return null
                else -> irCall(symbols.typeOf).apply { typeArguments[0] = type }
            }
            // A replacement JAR can remove a transitive ancestor altogether. It must not
            // prevent reading the direct edges or an unrelated branch without an index.
            if (ancestor.symbol == builtins.anyClass || owner.superTypes.any { it.classOrNull == ancestor.symbol } ||
                !ancestor.mayBeMissing(parent)) value
            else {
                guarded = true
                isolate(symbols, parent, ancestor, value, irNull(element.makeNullable()))
            }
        }
        return literalList(plugin, symbols, element, rows, guarded)
    }
}
