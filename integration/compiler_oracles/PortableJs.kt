package boundary

import io.heapy.reflekt.portable.catalogOf

private external val process: dynamic

open class Base
class Child : Base()
class Other

fun main() {
    val direct = listOf(Base(), Child(), Other()).filter { it is Base && it::class != Base::class }
    val count = if (process.argv[2] == "oracle") direct.size
        else catalogOf(Base::class, Child::class, Other::class).subtypesOf(Base::class).size
    println("portable.js|${direct.size}|$count")
}
