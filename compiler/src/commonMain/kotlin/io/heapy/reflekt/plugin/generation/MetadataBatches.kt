package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.addValueParameter
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.name.Name

// Reserve room under the JVM 65,535-byte Code limit for both type tokens and registrations.
internal const val REGISTRATION_LIMIT = 1024

// An annotation array may contain many values even when the element count of its outer list is small.
internal fun IrElement?.payloadSize(): Int = when (this) {
    is IrVararg -> 1 + elements.sumOf { it.payloadSize() }
    is IrContainerExpression -> 1 + statements.sumOf { it.payloadSize() }
    is IrVariable -> 1 + initializer.payloadSize()
    is IrTypeOperatorCall -> 1 + argument.payloadSize()
    is IrWhen -> 1 + branches.sumOf { it.result.payloadSize() }
    is IrFunctionAccessExpression -> 1 + arguments.sumOf { it.payloadSize() }
    null -> 0
    else -> 1
}

private fun IrAnnotationContainer.annotationSize(): Int =
    annotations.sumOf { annotation -> 1 + annotation.argumentMapping.values.sumOf { it.payloadSize() } }

// Generic tokens emit a separate projection for every nested argument of a signature.
private fun IrType.tokenSize(): Int =
    1 + ((this as? IrSimpleType)?.arguments?.sumOf { it.typeOrNull?.tokenSize() ?: 1 } ?: 0)

internal fun IrFunction.signatureSize(): Int = returnType.tokenSize() + parameters.sumOf { it.type.tokenSize() }

private fun IrFunction.registrationSize(): Int =
    signatureSize() + annotationSize() + parameters.sumOf { it.annotationSize() }

private fun IrDeclaration.rowSize(): Int = when (this) {
    is IrFunction -> registrationSize()
    is IrProperty -> annotationSize() + (getter?.registrationSize() ?: 0) + (setter?.registrationSize() ?: 0)
    is IrValueParameter -> 1 + annotationSize()
    else -> 0
}

/** Sections that share an initializer also share its bytecode budget. */
internal fun IrClass.canInlineTables(separateConstructors: Boolean): Boolean {
    var remaining = REGISTRATION_LIMIT - annotationSize()
    for (row in declarations) {
        if (separateConstructors && row is IrConstructor) continue
        remaining -= row.rowSize()
        if (remaining < 0) return false
    }
    return true
}

internal fun List<IrDeclaration>.batchEnd(start: Int, limit: Int = REGISTRATION_LIMIT) =
    batchEnd(start, limit) { it.rowSize() }

internal inline fun <T> List<T>.batchEnd(start: Int, limit: Int = REGISTRATION_LIMIT, cost: (T) -> Int): Int {
    require(start in 0..size && limit > 0)
    val end = start + minOf(limit, size - start)
    var remaining = REGISTRATION_LIMIT
    for (index in start until end) {
        remaining -= cost(get(index))
        // An oversized row must occupy its own helper and still advance the cursor.
        if (remaining < 0) return maxOf(index, start + 1)
    }
    return end
}

/** Validate a partition before emitting IR. A stalled cursor would allocate helpers indefinitely. */
internal inline fun forEachBatch(size: Int, endOf: (Int) -> Int, emit: (Int, Int) -> Unit) {
    var start = 0
    while (start < size) {
        val end = endOf(start)
        check(end > start && end <= size) { "Invalid metadata batch [$start, $end) for $size rows" }
        emit(start, end)
        start = end
    }
}

/** Pass the same builder through consecutive helpers so a split cannot finish a pending callable early. */
internal fun IrBlockBodyBuilder.registrationBatches(
    plugin: IrPluginContext, initializer: IrSimpleFunction, sink: IrValueParameter, name: String,
    size: Int, inlineSingle: Boolean = true, endOf: (Int) -> Int,
    emit: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter, Int, Int) -> Unit,
) {
    if (size == 0) return
    if (inlineSingle && endOf(0) == size) emit(initializer, sink, 0, size)
    else batchHelpers(plugin, initializer, sink, name, size, endOf, emit)
}

internal fun IrStatementsBuilder<*>.batchHelpers(
    plugin: IrPluginContext, initializer: IrDeclarationParent, sink: IrValueDeclaration, name: String,
    size: Int, endOf: (Int) -> Int,
    emit: IrBlockBodyBuilder.(IrSimpleFunction, IrValueParameter, Int, Int) -> Unit,
) {
    var index = 0
    forEachBatch(size, endOf) { start, end ->
        val part = plugin.irFactory.buildFun {
            this.name = Name.identifier("$name$index")
            returnType = plugin.irBuiltIns.unitType
            visibility = DescriptorVisibilities.LOCAL
            origin = IrDeclarationOrigin.LOCAL_FUNCTION
        }.apply { parent = initializer }
        val input = part.addValueParameter("input", sink.type)
        part.body = DeclarationIrBuilder(plugin, part.symbol).irBlockBody { emit(part, input, start, end) }
        +part
        +irCall(part).apply { arguments[0] = irGet(sink) }
        index++
    }
}
