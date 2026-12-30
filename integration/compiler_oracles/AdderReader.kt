package boundary

import domain.CompanionEntry
import io.heapy.reflekt.portable.catalogOf
import java.util.concurrent.atomic.DoubleAdder
import java.util.concurrent.atomic.LongAdder
import kotlin.reflect.KClass
import kotlin.reflect.full.allSuperclasses

private fun Collection<KClass<*>>.names() = map { it.simpleName }.sortedBy { it }

fun main(args: Array<String>) {
    check(CompanionEntry::class.java.classLoader.getResource("publish/CompileOnlyMarker.class") == null)
    if (args.single() == "oracle") {
        val left = LongAdder::class.allSuperclasses.names()
        val right = DoubleAdder::class.allSuperclasses.names()
        println("adders|$left|$right")
        return
    }
    val first = catalogOf(CompanionEntry::class, LongAdder::class)
    val last = catalogOf(DoubleAdder::class, CompanionEntry::class)
    val left = first["java.util.concurrent.atomic.LongAdder"]!!.ancestors.names()
    val right = last["java.util.concurrent.atomic.DoubleAdder"]!!.ancestors.names()
    println("adders|$left|$right")
}
