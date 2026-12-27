import kotlin.reflect.full.callSuspendBy

suspend fun f(
    p0: Int = 1, p1: Int = 1, p2: Int = 1, p3: Int = 1, p4: Int = 1, p5: Int = 1, p6: Int = 1, p7: Int = 1,
    p8: Int = 1, p9: Int = 1, p10: Int = 1, p11: Int = 1, p12: Int = 1, p13: Int = 1, p14: Int = 1, p15: Int = 1,
    p16: Int = 1, p17: Int = 1, p18: Int = 1, p19: Int = 1, p20: Int = 1, p21: Int = 1, p22: Int = 1, p23: Int = 1,
    p24: Int = 1, p25: Int = 1, p26: Int = 1, p27: Int = 1, p28: Int = 1, p29: Int = 1, p30: Int = 1, p31: Int = 2,
) = p0 + p31

suspend fun main() {
    println(f())
    println(::f.callSuspendBy(emptyMap()))
}
