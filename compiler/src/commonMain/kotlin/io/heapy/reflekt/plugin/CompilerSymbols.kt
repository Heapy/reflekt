package io.heapy.reflekt.plugin

import io.heapy.reflekt.contract.IndexFormat
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.MessageCollectorAccess
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.ir.builders.IrBuilderWithScope
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrEnumEntry
import org.jetbrains.kotlin.ir.expressions.impl.IrGetEnumValueImpl
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/** Symbols belong to a single IR generation. Never share them between compiler invocations. */
internal class CompilerSymbols(private val plugin: IrPluginContext) {
    private val functions = mutableMapOf<String, IrSimpleFunctionSymbol>()
    private val namespace = FqName("io.heapy.reflekt")

    private fun find(name: String) = plugin.finderForBuiltins()
        .findClass(ClassId.topLevel(namespace.child(Name.identifier(name))))?.owner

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

    fun helper(name: String) = functions.getOrPut(name) {
        plugin.finderForBuiltins().findFunctions(CallableId(namespace, Name.identifier(name))).single()
    }
}

internal fun IrBuilderWithScope.enumValue(type: IrType, entry: Enum<*>): IrGetEnumValueImpl {
    val symbol = requireNotNull(type.classOrNull).owner.declarations.filterIsInstance<IrEnumEntry>()
        .single { it.name.asString() == entry.name }.symbol
    return IrGetEnumValueImpl(startOffset, endOffset, type.makeNotNull(), symbol)
}
