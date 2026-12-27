package provider

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.fallback.FullFallback
import io.heapy.reflekt.platform.PlatformFallback
import java.util.ServiceLoader

data class Sample(val size: Int)

fun main() {
    val implementation: PlatformFallback = FullFallback()
    val loaded = ServiceLoader.load(PlatformFallback::class.java).single()
    check(loaded.javaClass == implementation.javaClass)
    check(loaded.classValue(Sample::class, ClassOperation.IS_DATA) == true)
    println("Standalone fallback provider OK")
}
