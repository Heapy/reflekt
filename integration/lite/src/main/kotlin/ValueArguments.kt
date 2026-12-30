package lite

import java.lang.reflect.InvocationTargetException
import kotlinx.reflect.lite.jvm.kotlin as asLite

@JvmInline
value class SmallId(val n: Int) {
    init { require(n > 0) }
}

@JvmInline
value class Payload(val text: String)

class ValueTarget {
    var calls = 0
    fun key(id: SmallId): Int { calls++; return id.n }
    fun text(data: Payload): String { calls++; return data.text }
    fun boxed(id: SmallId?): Int? { calls++; return id?.n }
}

// Lite exposes unboxed JVM slots. Rewritten Lite calls share Full's Kotlin binding rules.
fun compareLiteValueArguments(indexed: Boolean) {
    val target = ValueTarget()
    val members = ValueTarget::class.java.asLite.members
    // Native Lite passes this null straight to an int slot. Use the same JVM as the oracle.
    val unbox = Int::class.javaObjectType.getMethod("bitCount", Int::class.java)
    val rejected = runCatching { unbox.invoke(null, null) }.exceptionOrNull()
    check(rejected is IllegalArgumentException)
    fun verify(name: String, input: Any?, full: String, lite: String = full) {
        val fn = members.single { it.name == name }
        val expected = if (indexed) full else lite
        for (named in listOf(false, true)) {
            target.calls = 0
            val result = try {
                if (named) fn.callBy(fn.parameters.zip(listOf(target, input)).toMap())
                else fn.call(target, input)
            } catch (e: IllegalArgumentException) {
                val cause = if (!indexed && name == "key" && input == null) rejected.cause?.javaClass else null
                check(e.javaClass == IllegalArgumentException::class.java && e.cause?.javaClass == cause)
                "rejected"
            } catch (e: InvocationTargetException) {
                check(e.cause?.javaClass == NullPointerException::class.java)
                "target-null"
            }
            val actual = "$result/${target.calls}"
            check(actual == expected) { "value $name($input) named=$named indexed=$indexed expected $expected got $actual" }
        }
    }
    verify("key", null, "0/1", "rejected/0")
    verify("key", SmallId(9), "9/1", "rejected/0")
    verify("key", 1, "rejected/0", "1/1")
    verify("text", null, "target-null/0")
    verify("text", Payload("p"), "p/1", "rejected/0")
    verify("text", "raw", "rejected/0", "raw/1")
    verify("boxed", null, "null/1")
    verify("boxed", SmallId(10), "10/1")
    verify("boxed", 10, "rejected/0")
    println("lite value arguments OK")
}
