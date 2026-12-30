package boundary

import kotlin.reflect.*
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.superclasses

class Sentinel
interface Work
class Job(val code: Int) : Work {
    fun run() = code
}

private fun render(item: Any?): String = when (item) {
    is Collection<*> -> item.map(::render).sorted().toString()
    is KFunction<*> -> "fun " + item.name
    is KProperty<*> -> "val " + item.name
    is KType -> "type " + render(item.classifier)
    is KClass<*> -> item.simpleName ?: "anonymous"
    else -> "unknown"
}

fun main() {
    val index = linkedMapOf<String, Any>()
    index["create"] = Job::class.constructors.single()
    index["all"] = Job::class.constructors
    index["commands"] = Job::class.declaredMemberFunctions
    index["fields"] = Job::class.declaredMemberProperties
    index["parents"] = Job::class.supertypes
    index["owners"] = Job::class.superclasses
    println("jobs|" + index.mapValues { render(it.value) })
}
