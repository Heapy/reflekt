package cases

import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.full.declaredMembers

open class OrderParent {
    fun other() = 0
    val inherited = 1
    fun base() = 2
}

class OrderChild : OrderParent() {
    fun zeta() = 3
    val omega = 4
    fun alpha() = 5
    val beta = 6
}

private fun orderOf(members: Collection<KCallable<*>>): List<Any> {
    val visited = mutableListOf<String>()
    members.first { visited += it.name; it.name == "omega" }
    return listOf(members.map { it.name }, members.first().name, visited)
}

fun compareMemberOrder(owner: KClass<OrderChild>) {
    println("case order-members " + listOf(orderOf(OrderChild::class.members), orderOf(owner.members)))
    println("case order-declared " + listOf(orderOf(OrderChild::class.declaredMembers), orderOf(owner.declaredMembers)))
}
