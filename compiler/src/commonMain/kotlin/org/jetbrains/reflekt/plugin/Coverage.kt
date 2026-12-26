package org.jetbrains.reflekt.plugin

import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.MessageCollectorAccess
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import java.util.Locale

/** Counts only source operations visited in this compiler invocation, including an incremental invocation. */
@OptIn(MessageCollectorAccess::class)
internal class Coverage(private val configuration: CompilerConfiguration) {
    private val mode = configuration.get(modeKey, Mode.HYBRID)
    private var direct = 0
    private var indexed = 0
    private var platform = 0

    fun record(file: IrFile, call: IrCall, folded: IrExpression, result: IrExpression) {
        if (mode == Mode.HYBRID || call.startOffset < 0) return
        val target = call.symbol.owner
        val name = target.fqNameWhenAvailable?.asString() ?: return
        val operation = target.correspondingPropertySymbol?.owner?.name?.asString() ?: target.name.asString()
        val java = name.startsWith("java.lang.reflect.") ||
            name.startsWith("java.lang.Class.") && (operation == "forName" || operation.startsWith("getDeclared"))
        val standard = name.startsWith("kotlinx.reflect.lite.") || name.startsWith("kotlin.reflect.full.") || name.startsWith("kotlin.reflect.jvm.") ||
            name.startsWith("kotlin.reflect.K") && operation !in safe
        val explicit = name.startsWith("org.jetbrains.reflekt.Reflekt.") && operation in setOf(
            "createInstance", "constructor", "properties", "methods", "constructors",
        )
        if (!java && !standard && !explicit) return
        if (folded !== call) {
            direct++
            return
        }
        val reason = if (result !== call || explicit) {
            indexed++
            "indexed operation may require JVM fallback"
        } else {
            platform++
            "unsupported operation requires JVM reflection"
        }
        val entry = file.fileEntry
        val location = CompilerMessageLocation.create(entry.name, entry.getLineNumber(call.startOffset) + 1,
            entry.getColumnNumber(call.startOffset) + 1, null)
        configuration.messageCollector.report(
            if (mode == Mode.STRICT) CompilerMessageSeverity.ERROR else CompilerMessageSeverity.INFO,
            "Reflekt $mode: $operation ($reason)", location,
        )
    }

    fun finish() {
        if (mode != Mode.REPORT) return
        val total = direct + indexed + platform
        val rate = if (total == 0) "n/a" else String.format(Locale.ROOT, "%.1f%%", 100.0 * direct / total)
        configuration.messageCollector.report(CompilerMessageSeverity.INFO,
            "Reflekt compilation report: calls=$total direct=$direct indexed=$indexed fallback=$platform directCoverage=$rate")
    }

    private val safe = setOf("simpleName", "qualifiedName", "isInstance", "name", "equals", "hashCode", "toString",
        "type", "kind", "index", "isOptional", "isVararg", "variance", "upperBounds", "isReified",
        "classifier", "arguments", "isMarkedNullable", "get", "set", "invoke")
}
