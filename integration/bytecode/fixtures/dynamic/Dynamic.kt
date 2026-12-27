package golden

import kotlin.reflect.KClass
import kotlinx.reflect.lite.KClass as LiteClass
import kotlinx.reflect.lite.jvm.kotlin as asLite

private var evaluations = 0

fun receiver(): Target {
    evaluations++
    return Target(11)
}

fun literalCall(input: Int) = Target::class.members.single { it.name == "plus" }.call(receiver(), input)

fun findAndConstruct(type: KClass<Target>, input: Int) = type.constructors.single().call(input)

fun findAndInvoke(type: KClass<Target>, target: Target, input: Int) =
    type.members.single { it.name == "plus" }.call(target, input) as Int

fun liteType(type: Class<Target>) = type.asLite

fun liteInvoke(type: LiteClass<Target>, target: Target, input: Int) =
    type.members.single { it.name == "plus" }.call(target, input) as Int

fun main() {
    check(literalCall(6) == 17 && evaluations == 1)
    val type = Target::class
    val target = findAndConstruct(type, 17)
    check(target.number == 17)
    check(findAndInvoke(type, target, 8) == 25)
    check(liteInvoke(liteType(type.java), target, 9) == 26)
    println("Dynamic verification passed")
}
