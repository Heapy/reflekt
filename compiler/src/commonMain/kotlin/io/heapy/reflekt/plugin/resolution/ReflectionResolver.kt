package io.heapy.reflekt.plugin.resolution

import io.heapy.reflekt.plugin.analysis.LiteralTarget
import io.heapy.reflekt.plugin.recognition.*
import io.heapy.reflekt.plugin.recognition.Surface.*
import io.heapy.reflekt.plugin.resolution.Resolution.*

/** A single decision is used for lowering, reporting and STRICT. */
internal sealed class Resolution(val risk: String? = null) {
    data object Constant : Resolution()
    data object Direct : Resolution()
    data object Standard : Resolution()
    data class Indexed(val mayFallback: Boolean = true) :
        Resolution(if (mayFallback) "indexed operation may require JVM fallback" else null)
    data class Fallback(val reason: String) : Resolution(reason)
    data class Invalid(val reason: String) : Resolution(reason)
    data object Unsupported : Resolution("unsupported operation requires JVM reflection")
}

internal data class ResolvedCall(val operation: ReflectionOperation, val resolution: Resolution) {
    // Adapter methods and DSL handles already implement their indexed behavior, even for
    // references without a body. Only operations below require a rewritten call site.
    val needsBridge: Boolean get() = resolution is Indexed && operation.surface != DSL && when (operation.rule) {
        is Rule.ClassQuery -> operation.surface != LITE
        is Rule.Helper, is Rule.Callable -> true
        else -> false
    }
}

internal class ReflectionResolver(
    private val rewriteStandard: Boolean, private val liteAvailable: () -> Boolean = { true },
) {
    fun resolve(
        operation: ReflectionOperation, classReceiver: Boolean, literal: LiteralTarget? = null,
    ): ResolvedCall {
        val route = resolve(operation.rule, operation.surface, classReceiver)
        val resolution = when {
            operation.surface == DSL && literal?.missingConstructor == true ->
                Invalid("Reflekt requires one public constructor with no required parameters for ${literal.type.name}")
            route is Indexed && route.mayFallback && literal?.indexCovers() == true -> Indexed(mayFallback = false)
            else -> route
        }
        return ResolvedCall(operation, resolution)
    }

    // A reference without an IR body keeps the original accessor. A rich reference is visited as a call.
    fun reference(operation: ReflectionOperation): ResolvedCall {
        val decision = resolve(operation, classReceiver = true)
        return if (decision.needsBridge)
            ResolvedCall(operation, Fallback("callable reference has no body to rewrite"))
        else decision
    }

    private fun resolve(rule: Rule, surface: Surface, classReceiver: Boolean): Resolution = when {
        rule == Rule.Unsupported -> Unsupported
        rule == Rule.Standard -> Standard
        rule == Rule.Catalog -> Indexed(mayFallback = false)
        rule is Rule.Intrinsic && surface == KOTLIN -> Standard
        surface != DSL && !rewriteStandard -> Fallback("reflection rewriting is disabled")
        surface == LITE && !liteAvailable() -> Fallback("Lite adapter is absent. Enable reflekt { lite.set(true) }")
        rule is Rule.ClassQuery && surface == KOTLIN && !classReceiver ->
            Fallback("class index requires a KClass receiver")
        rule == Rule.Intrinsic.CLASS_OF -> Standard
        rule is Rule.Helper -> Indexed(rule.mayFallback)
        else -> Indexed()
    }
}
