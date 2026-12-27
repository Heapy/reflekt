package io.heapy.reflekt.plugin.diagnostics

import io.heapy.reflekt.plugin.recognition.key
import io.heapy.reflekt.plugin.resolution.*
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey
import org.jetbrains.kotlin.config.MessageCollectorAccess
import org.jetbrains.kotlin.config.messageCollector
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.expressions.IrExpression
import java.util.Locale

internal enum class Mode { HYBRID, STRICT, REPORT }
internal val traceDecisions = CompilerConfigurationKey<Boolean>("Trace individual REPORT decisions")
internal val modeKey = CompilerConfigurationKey<Mode>("Reflekt compilation mode")

/** Visits source operations from the current invocation, including a partial incremental build. */
@OptIn(MessageCollectorAccess::class)
internal class CoverageReport(private val configuration: CompilerConfiguration) {
    private val mode = configuration.get(modeKey, Mode.HYBRID)
    private val trace = mode == Mode.REPORT && configuration.get(traceDecisions, false)
    private var ordinal = 0
    private var constants = 0
    private var direct = 0
    private var standard = 0
    private var indexed = 0
    private var fallback = 0
    private var unsupported = 0

    fun record(file: IrFile, call: IrExpression, decision: ResolvedCall) {
        val invalid = decision.resolution as? Resolution.Invalid
        if (invalid == null && (mode == Mode.HYBRID || call.startOffset < 0)) return
        val resolution = decision.resolution
        when (resolution) {
            Resolution.Constant -> constants++
            Resolution.Direct -> direct++
            Resolution.Standard -> standard++
            is Resolution.Indexed -> indexed++
            is Resolution.Fallback -> fallback++
            Resolution.Unsupported, is Resolution.Invalid -> unsupported++
        }
        val reason = resolution.risk
        if (reason == null && !trace) return
        val entry = file.fileEntry
        val location = if (call.startOffset < 0) null else CompilerMessageLocation.create(entry.name, entry.getLineNumber(call.startOffset) + 1,
            entry.getColumnNumber(call.startOffset) + 1, null)
        if (trace) {
            configuration.messageCollector.report(
                CompilerMessageSeverity.INFO,
                "Reflekt decision ${++ordinal} ${decision.operation.key()} " +
                    "${resolution.javaClass.simpleName} risk=${reason != null}", location,
            )
        }
        if (reason == null) return
        configuration.messageCollector.report(
            if (invalid != null || mode == Mode.STRICT) CompilerMessageSeverity.ERROR else CompilerMessageSeverity.INFO,
            invalid?.reason ?: "Reflekt $mode: ${decision.operation.signature.name} ($reason)", location,
        )
    }

    fun finish() {
        if (mode != Mode.REPORT) return
        val total = constants + direct + standard + indexed + fallback + unsupported
        val selected = constants + direct + indexed
        val coverage = if (total == standard) "n/a"
            else String.format(Locale.ROOT, "%.1f%%", 100.0 * selected / (total - standard))
        configuration.messageCollector.report(CompilerMessageSeverity.INFO,
            "Reflekt compilation report: calls=$total constants=$constants direct=$direct standard=$standard " +
                "indexed=$indexed fallback=$fallback unsupported=$unsupported supportedCoverage=$coverage")
    }
}
