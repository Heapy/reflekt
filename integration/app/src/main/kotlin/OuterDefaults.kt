package demo

import kotlin.reflect.*
import kotlin.reflect.full.*

class Envelope(private val prefix: String) {
    var reads = 0
    private fun next() = prefix + ++reads

    inner class Message(
        val a: String = next(),
        val b: String = a + next(),
        val c: String = b + "!",
        val d: String = c + "?",
    ) {
        @get:JvmName("\$reflekt\$outer")
        val enclosing: Envelope get() = this@Envelope

        // The extension also reserves the JVM signature of the first suffixed static accessor.
        @get:JvmName("access\$\$reflekt\$outer_")
        val Message.reservedOwner: Envelope get() = this@Envelope

        fun render(
            first: String = this@Envelope.next(),
            second: String = first + next(),
            third: String = second + d,
            last: String = third + "?",
        ) = listOf(first, second, third, last)

        fun delayed(first: String = a, second: String = b, third: String = c, body: () -> String = { next() }) =
            first + second + third + body()
    }
}

fun outerDefaults() {
    val type = Envelope.Message::class
    val ctor = type.primaryConstructor!!
    val fn = type.members.single { it.name == "render" }
    for (mask in 0..15) {
        val outer = Envelope("v")
        fun supplied(i: Int) = mask and (1 shl i) != 0
        fun arguments(call: KCallable<*>, receiver: Any) = buildMap {
            put(call.parameters.first(), receiver)
            for (i in 0..3) if (supplied(i)) put(call.parameters[i + 1], "s$i")
        }
        var expectedReads = 0
        fun next() = "v" + ++expectedReads
        fun expected(third: String): List<String> {
            val a = if (supplied(0)) "s0" else next()
            val b = if (supplied(1)) "s1" else a + next()
            val c = if (supplied(2)) "s2" else b + third
            val d = if (supplied(3)) "s3" else c + "?"
            return listOf(a, b, c, d)
        }
        val value = ctor.callBy(arguments(ctor, outer))
        check(value.enclosing === outer)
        check(with(value) { value.reservedOwner } === outer)
        check(listOf(value.a, value.b, value.c, value.d) == expected("!"))
        check(outer.reads == expectedReads)
        check(fn.callBy(arguments(fn, value)) == expected(value.d))
        check(outer.reads == expectedReads)
        val delayed = type.members.single { it.name == "delayed" }
        check(delayed.callBy(mapOf(delayed.instanceParameter!! to value)) == value.a + value.b + value.c + next())
        check(outer.reads == expectedReads)
    }
    check(type.declaredMemberFunctions.map { it.name }.toSet() == setOf("render", "delayed"))
}
