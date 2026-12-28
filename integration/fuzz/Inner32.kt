package harness

import kotlin.reflect.full.primaryConstructor

// Reduced case from the inner-constructor mask sweep. The outer receiver must
// not consume the first default bit or allocate a second mask at arity 32.
class Host(private val seed: Int) {
    var count = 0
    fun next(): Int = seed + ++count

    inner class Message(
        p0: Int = next(), p1: Int = next(), p2: Int = next(), p3: Int = next(),
        p4: Int = next(), p5: Int = next(), p6: Int = next(), p7: Int = next(),
        p8: Int = next(), p9: Int = next(), p10: Int = next(), p11: Int = next(),
        p12: Int = next(), p13: Int = next(), p14: Int = next(), p15: Int = next(),
        p16: Int = next(), p17: Int = next(), p18: Int = next(), p19: Int = next(),
        p20: Int = next(), p21: Int = next(), p22: Int = next(), p23: Int = next(),
        p24: Int = next(), p25: Int = next(), p26: Int = next(), p27: Int = next(),
        p28: Int = next(), p29: Int = next(), p30: Int = next(), p31: Int = next(),
    ) {
        val values = listOf(
            p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, p10, p11, p12, p13, p14, p15,
            p16, p17, p18, p19, p20, p21, p22, p23, p24, p25, p26, p27, p28, p29, p30, p31,
        )
    }
}

fun inner32() {
    observe("inner32", "mask") {
        val fn = Host.Message::class.primaryConstructor!!
        val host = Host(123)
        val message = fn.callBy(mapOf(fn.parameters.first() to step("host", host)))
        listOf(message.values, host.count)
    }
}
