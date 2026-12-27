package probe

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.UndeclaredThrowableException
import kotlin.reflect.KParameter
import kotlin.reflect.KVariance
import kotlin.reflect.KVisibility
import kotlinx.reflect.lite.KParameter as LiteParameter
import kotlinx.reflect.lite.KVariance as LiteVariance
import kotlinx.reflect.lite.KVisibility as LiteVisibility
import kotlinx.reflect.lite.full.callSuspend
import support.items
import support.text

private val events = mutableListOf<String>()

private fun ordinary(): InvocationTargetException {
    events += "wrapped"
    return InvocationTargetException(IllegalStateException("failure"), "outer")
}

suspend fun main() {
    check(runCatching { text().callSuspend("one") }.exceptionOrNull()?.message == "source 1 one")
    check(runCatching { items().callSuspend("two") }.exceptionOrNull()?.message == "binary two")
    check(KVisibility.values().toList() == KVisibility.entries)
    check(KVisibility.PUBLIC.name == "PUBLIC")
    check(KVisibility.valueOf("INTERNAL") == KVisibility.INTERNAL)
    check(KVisibility.entries.map { it.ordinal } == KVisibility.entries.indices.toList())
    check(KVariance.OUT.name == "OUT" && KVariance.IN.compareTo(KVariance.OUT) < 0)
    check(KParameter.Kind.VALUE.ordinal == KParameter.Kind.entries.indexOf(KParameter.Kind.VALUE))
    check(KParameter.Kind::name.get(KParameter.Kind.VALUE) == "VALUE")
    check(LiteVisibility.values().toList() == LiteVisibility.entries)
    check(LiteVisibility.PUBLIC.name == "PUBLIC")
    check(LiteVisibility.valueOf("INTERNAL") == LiteVisibility.INTERNAL)
    check(LiteVisibility.entries.map { it.ordinal } == LiteVisibility.entries.indices.toList())
    check(LiteVariance.OUT.name == "OUT" && LiteVariance.IN.compareTo(LiteVariance.OUT) < 0)
    check(LiteParameter.Kind.VALUE.ordinal == LiteParameter.Kind.entries.indexOf(LiteParameter.Kind.VALUE))
    check(LiteParameter.Kind::name.get(LiteParameter.Kind.VALUE) == "VALUE")
    check(ordinary().targetException.message == "failure")
    check(ordinary().getTargetException().message == "failure")
    check(ordinary().cause?.message == "failure")
    check(ordinary().message == "outer")
    val wrapped = UndeclaredThrowableException(ordinary())
    check(wrapped.undeclaredThrowable === wrapped.cause)
    check(events == List(5) { "wrapped" })
    println("ordinary $events")
}
