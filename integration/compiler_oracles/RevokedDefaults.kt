package boundary

import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.jvm.isAccessible

private val events = mutableListOf<String>()

class Balance {
    private fun change(amount: Int, fee: Int = 3.also { events += "fee" }): Int {
        events += "change"
        return amount - fee
    }
}

fun main(args: Array<String>) {
    val subject = Balance()
    val method = subject::class.declaredMemberFunctions.single()
    val (owner, amount, fee) = method.parameters
    val input = mapOf(owner to subject, amount to 12)
    val before = method.isAccessible
    method.isAccessible = true
    val first = method.callBy(input)
    val allowed = method.isAccessible
    method.isAccessible = false
    val after = method.isAccessible
    // Full leaves its synthetic default stub accessible (F6). Check denial on its explicit call.
    val revoked = if (args.single() == "oracle") input + (fee to 3) else input
    val second = try {
        method.callBy(revoked)
    } catch (_: IllegalAccessException) {
        "rejected"
    } catch (failure: kotlin.reflect.full.IllegalCallableAccessException) {
        check(failure.cause is IllegalAccessException)
        "rejected"
    }
    println("revoke|$before:$allowed:$after|$first|$second|$events")
}
