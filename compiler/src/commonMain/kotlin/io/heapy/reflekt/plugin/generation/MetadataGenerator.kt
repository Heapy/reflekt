package io.heapy.reflekt.plugin.generation

import io.heapy.reflekt.Optimization
import io.heapy.reflekt.plugin.optimization.hasPlainClassFacts
import io.heapy.reflekt.plugin.CompilerSymbols
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.Completeness
import io.heapy.reflekt.plugin.analysis.*
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*

private const val ROWS_PER_METHOD = 48
// An annotation contributes both an instance and a type registration to a member row.
private const val ANNOTATIONS_PER_METHOD = 1024

private fun IrFunction.annotationCount(): Int = annotations.size + parameters.sumOf { it.annotations.size }

private fun List<IrDeclaration>.batchEnd(start: Int): Int {
    val end = minOf(start + ROWS_PER_METHOD, size)
    var annotations = 0
    for (index in start until end) {
        val row = get(index)
        annotations += when (row) {
            is IrFunction -> row.annotationCount()
            is IrProperty -> row.annotations.size + (row.getter?.annotationCount() ?: 0) + (row.setter?.annotationCount() ?: 0)
            else -> row.annotations.size
        }
        if (index > start && annotations > ANNOTATIONS_PER_METHOD) return index
    }
    return end
}

private val storedOperations = ClassOperation.entries.filter { it.stored }

/** Keep reflective operations in a separate lazy initializer for each indexed class. */
internal class MetadataGenerator(
    private val plugin: IrPluginContext,
    private val symbols: CompilerSymbols,
    disabled: Set<Optimization>,
) {
    private val compact = Optimization.COMPACT_METADATA !in disabled
    private val builtins = plugin.irBuiltIns
    private val members = MemberGenerator(plugin, symbols)
    private val complete = symbols.metadataMethod("complete")
    private val registrations = CallableMetadataGenerator(plugin, symbols, members, disabled)

    private fun IrBlockBodyBuilder.emit(
        parent: IrSimpleFunction, sink: IrValueParameter, target: IrFunction, property: IrProperty? = null,
        generic: GenericTokens? = null,
    ) = registrations.generate(this, parent, sink, target, property, generic)

    fun property(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        members.property(builder, parent, target)

    fun topLevelProperty(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrProperty) =
        builder.lambda(plugin, parent, symbols.metadataBuilder.defaultType, builtins.unitType) { initializer, sink ->
            emit(initializer, sink, requireNotNull(target.getter), target)
            target.setter?.let { emit(initializer, sink, it, target) }
        }

    fun topLevel(builder: IrBuilderWithScope, parent: IrSimpleFunction, target: IrSimpleFunction) =
        builder.lambda(plugin, parent, symbols.metadataBuilder.defaultType, builtins.unitType) { initializer, sink -> emit(initializer, sink, target) }

    fun constructors(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass): IrExpression? {
        if (owner.kind != ClassKind.CLASS || owner.modality !in setOf(Modality.OPEN, Modality.FINAL) ||
            owner.isInner || owner.typeParameters.isNotEmpty()) return null
        return builder.lambda(plugin, parent, symbols.metadataBuilder.defaultType, builtins.unitType) { initializer, sink ->
            emitConstructors(initializer, sink, owner, null)
        }
    }

    private fun IrBlockBodyBuilder.store(sink: IrValueParameter, operation: ClassOperation, value: IrExpression) {
        +irCall(symbols.metadataMethod(operation.kotlinName)).apply {
            arguments[0] = irGet(sink)
            arguments[1] = value
        }
    }

    private fun IrBlockBodyBuilder.markComplete(sink: IrValueParameter, mask: Int) {
        if (mask != 0) +irCall(complete).apply {
            arguments[0] = irGet(sink)
            arguments[1] = irInt(mask)
        }
    }

    private fun IrBlockBodyBuilder.emitConstructors(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?,
    ) {
        if (owner.primaryConstructor == null) markComplete(sink, Completeness.PRIMARY)
        val complete = emitRows(initializer, sink, generic, "constructors", owner.constructors.toList()) { fn, input, tokens, ctor ->
            canGenerateInvoker(ctor) && emit(fn, input, ctor, generic = tokens)
        }
        if (complete) markComplete(sink, Completeness.CONSTRUCTORS)
    }

    fun generate(builder: IrBuilderWithScope, parent: IrSimpleFunction, owner: IrClass, separateConstructors: Boolean) =
        builder.lambda(plugin, parent, symbols.metadataBuilder.defaultType, builtins.unitType) { initializer, sink ->
            val tokens = if (owner.typeParameters.isEmpty() || owner.isInner) null else GenericTokens(symbols, this, sink, owner)
            val generic = tokens?.takeIf { it.declare() }
            emitClassFacts(initializer, sink, owner, generic)
            if ((tokens != null && generic == null) || !owner.supportsCallableIndex()) return@lambda
            if (owner.kind == ClassKind.CLASS && owner.modality in setOf(Modality.OPEN, Modality.FINAL)) {
                if (!separateConstructors) emitConstructors(initializer, sink, owner, generic)
            } else if (owner.kind != ClassKind.CLASS && owner.kind != ClassKind.ENUM_CLASS) {
                markComplete(sink, Completeness.PRIMARY or Completeness.CONSTRUCTORS)
            }
            if (owner.kind == ClassKind.ENUM_CLASS) emitEnumStatics(initializer, sink, owner)
            emitMembers(initializer, sink, owner, generic)
        }

    private fun IrBlockBodyBuilder.emitClassFacts(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?,
    ) {
        if (compact && owner.hasPlainClassFacts(plugin)) {
            +irCall(symbols.metadataMethod("plainClass")).apply {
                arguments[0] = irGet(sink)
                arguments[1] = ownerToken(owner)
            }
        } else for (operation in storedOperations) {
            val value = if (operation == ClassOperation.SEALED_SUBCLASSES && owner.modality != Modality.SEALED)
                emptyListExpression()
            else members.lower(this, initializer, owner, null, operation, generic?.let { it::token })
            if (value != null) store(sink, operation, value)
        }
    }

    private fun IrBlockBodyBuilder.emitMembers(
        initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass, generic: GenericTokens?,
    ) {
        val functionsComplete = emitRows(initializer, sink, generic, "methods",
            owner.declarations.filterIsInstance<IrSimpleFunction>()) { enclosing, input, tokens, fn ->
            when {
                !fn.isInstanceMethod() -> true
                !fn.supportsMethodIndex() -> false
                else -> emit(enclosing, input, fn, generic = tokens)
            }
        }
        val propertiesComplete = emitRows(initializer, sink, generic, "properties",
            owner.declarations.filterIsInstance<IrProperty>()) { enclosing, input, tokens, property ->
            emitProperty(enclosing, input, tokens, property)
        }
        val functions = if (functionsComplete) Completeness.FUNCTIONS else 0
        val properties = if (propertiesComplete) Completeness.PROPERTIES else 0
        markComplete(sink, functions or properties)
    }
    private fun IrBlockBodyBuilder.emitProperty(
        enclosing: IrSimpleFunction, sink: IrValueParameter, generic: GenericTokens?, property: IrProperty,
    ): Boolean {
        if (!property.supportsPropertyIndex()) return false
        val getter = requireNotNull(property.getter)
        if (getter.dispatchReceiverParameter == null) return true
        val setter = property.setter
        val read = emit(enclosing, sink, getter, property, generic)
        return if (setter == null) read else emit(enclosing, sink, setter, property, generic) && read
    }

    /** Split registration methods at row or annotation limits to stay below the JVM code size limit. */
    private fun <T : IrDeclaration> IrBlockBodyBuilder.emitRows(
        initializer: IrSimpleFunction, sink: IrValueParameter, generic: GenericTokens?, name: String, rows: List<T>,
        emit: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter, GenericTokens?, T) -> Boolean,
    ): Boolean {
        var complete = true
        var start = 0
        var index = 0
        while (start < rows.size) {
            val end = rows.batchEnd(start)
            if (start == 0 && end == rows.size) {
                for (row in rows) if (!emit(initializer, sink, generic, row)) complete = false
                return complete
            }
            val part = plugin.irFactory.buildFun {
                this.name = Name.identifier("$name$index")
                returnType = builtins.unitType
                visibility = DescriptorVisibilities.LOCAL
                origin = IrDeclarationOrigin.LOCAL_FUNCTION
            }.apply { parent = initializer }
            val input = part.addValueParameter("input", sink.type)
            part.body = DeclarationIrBuilder(plugin, part.symbol).irBlockBody {
                val tokens = generic?.inScope(this, input)
                for (i in start until end) if (!emit(part, input, tokens, rows[i])) complete = false
            }
            +part
            +irCall(part).apply { arguments[0] = irGet(sink) }
            start = end
            index++
        }
        return complete
    }

    private fun IrBlockBodyBuilder.emitEnumStatics(initializer: IrSimpleFunction, sink: IrValueParameter, owner: IrClass) {
        val functions = owner.declarations.filterIsInstance<IrSimpleFunction>().filter {
            it.dispatchReceiverParameter == null && it.name.asString() in setOf("values", "valueOf")
        }
        val entries = owner.declarations.filterIsInstance<IrProperty>().singleOrNull {
            it.getter?.dispatchReceiverParameter == null && it.name.asString() == "entries"
        } ?: return
        val getter = entries.getter ?: return
        if (functions.size != 2 || !functions.all { emit(initializer, sink, it) }) return
        if (emit(initializer, sink, getter, entries)) markComplete(sink, Completeness.STATICS)
    }

    private fun IrBuilderWithScope.emptyListExpression() = irCall(symbols.emptyList, builtins.listClass.typeWith(builtins.anyType)).apply {
        typeArguments[0] = builtins.anyType
    }
}

internal fun IrBuilderWithScope.ownerToken(owner: IrClass) = IrClassReferenceImpl(
    startOffset, endOffset, context.irBuiltIns.kClassClass.starProjectedType, owner.symbol, owner.symbol.starProjectedType,
)
