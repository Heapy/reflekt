package boundary

import kotlin.reflect.KClass

class Worker : Thread()

private fun inherited(owner: KClass<*>) = owner.members.single { it.name == "getStackTrace" }.name

fun main() {
    println("member|" + inherited(Worker::class))
}
