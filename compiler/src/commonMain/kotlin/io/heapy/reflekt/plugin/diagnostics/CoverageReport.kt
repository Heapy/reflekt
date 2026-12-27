package io.heapy.reflekt.plugin.diagnostics

import io.heapy.reflekt.plugin.recognition.Form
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
    private data class Site(val location: CompilerMessageLocation?, val name: String, val reason: String)

    private val mode = configuration.get(modeKey, Mode.HYBRID)
    private val trace = mode == Mode.REPORT && configuration.get(traceDecisions, false)
    private val diagnostics = if (mode == Mode.HYBRID) null else linkedMapOf<Site, MutableList<Form>>()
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
        if (invalid != null) {
            configuration.messageCollector.report(CompilerMessageSeverity.ERROR, invalid.reason, location)
            return
        }
        val signature = decision.operation.signature
        val site = Site(location, signature.name, reason)
        checkNotNull(diagnostics).getOrPut(site) { ArrayList(1) }.add(signature.form)
    }

    // Kotlin coalesces identical messages at one position. ++property can read, write and read there.
    private fun report(site: Site, forms: List<Form>) {
        val severity = if (mode == Mode.STRICT) CompilerMessageSeverity.ERROR else CompilerMessageSeverity.INFO
        val counts = if (forms.size > 1) IntArray(Form.entries.size) else null
        for (form in forms) {
            val label = if (counts == null) "" else {
                val occurrence = ++counts[form.ordinal]
                ", ${form.name.lowercase()}" + if (occurrence > 1) " #$occurrence" else ""
            }
            configuration.messageCollector.report(
                severity, "Reflekt $mode: ${site.name} (${site.reason}$label)", site.location,
            )
        }
    }

    fun finish() {
        val pending = diagnostics ?: return
        for ((site, forms) in pending) report(site, forms)
        pending.clear()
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
