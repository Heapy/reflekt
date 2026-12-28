package boundary

import io.heapy.reflekt.portable.catalogOf

private external val process: dynamic

open class Base
class Child : Base()
class Other

fun main() {
    val direct = listOf(Base(), Child(), Other()).filter { it is Base && it::class != Base::class }.map { it::class }
    val selected = if (process.argv[2] == "oracle") direct
        else catalogOf(Base::class, Child::class, Other::class).subtypesOf(Base::class).map { it.type }
    println("portable.js|${direct.size}|${selected.size}|${direct.map { it.simpleName }}|${selected.map { it.simpleName }}")
}
