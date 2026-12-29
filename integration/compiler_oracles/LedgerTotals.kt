package boundary

import kotlin.reflect.full.declaredMemberFunctions

private val events = mutableListOf<String>()

class Ledger {
    fun total(row: Long, vararg amounts: Int): Long {
        events += "$row:${amounts.size}"
        return 10 * row + amounts.sum()
    }
}

object Audit {
    @JvmStatic fun record(action: String, delta: Double): String {
        events += action
        return "$action:$delta"
    }
}

private inline fun invalid(block: () -> Unit) {
    try {
        block()
        events += "accepted"
    } catch (_: IllegalArgumentException) {
        // Only invalid receiver, count and array types are supplied here.
    }
}

@Suppress("UNCHECKED_CAST")
fun main() {
    val subject = Ledger()
    val method = Ledger::class.declaredMemberFunctions.single()
    val total = method as Function3<Any?, Any?, Any?, *>
    val record = Audit::class.declaredMemberFunctions.single() as Function3<Any?, Any?, Any?, *>
    invalid { total(Audit, 1, intArrayOf(2)) }
    invalid { total(subject, 2.5, intArrayOf(1)) }
    invalid { total(subject, 3, arrayOf(1)) }
    invalid { record(subject, "wrong", 1) }
    invalid { record(null, "missing", 2) }
    invalid { record(Audit, 1, 2) }
    val rejected = events.toList()
    val scalar = total(subject, 3.toByte(), intArrayOf(5, 6))
    val direct = method.call(subject, 4.toShort(), intArrayOf(2))
    val keys = method.parameters
    val absent = method.callBy(mapOf(keys[0] to subject, keys[1] to 5))
    val entry = record(Audit, "saved", 7)
    println("ledger|$rejected|$scalar|$direct|$absent|$entry|$events")
}
