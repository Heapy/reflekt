package frozen

import excluded.*
import kotlin.reflect.*
import kotlin.reflect.full.*

open class JavaChild : external.JavaParent() { fun mine() = 2 }
class JavaLeaf : JavaChild()

private fun names(items: Collection<KCallable<*>>) = items.map { it.name }.sorted()

private fun unique(instance: Any, invoke: Boolean, find: () -> KCallable<*>): Any? {
    val result = try { find() } catch (_: IllegalArgumentException) { return "overloaded" }
    return if (invoke) result.call(instance) else result.name
}

fun main(args: Array<String>) {
    val full = args.single() == "full"
    if (full) checkInternal(minimal = false, indexed = true)
    println("outside members=" + names(outsideMembers()))
    println("outside functions=" + names(outsideFunctions()))
    println("outside properties=" + names(outsideProperties()))
    println("outside declared=" + names(outsideDeclared()))
    println("outside single=" + unique(Outside(), full, ::outsideSingle))
    println("java members=" + names(JavaChild::class.members))
    println("java functions=" + names(JavaChild::class.memberFunctions))
    println("java declared=" + names(JavaChild::class.declaredMembers))
    println("java single=" + unique(JavaChild(), full) { JavaChild::class.members.single { it.name == "foo" } })
    println("java leaf=" + names(JavaLeaf::class.members))
    println("across files=" + names(otherMembers()))
    if (full) for (type in listOf(Outside::class, JavaChild::class, JavaLeaf::class)) {
        println("dynamic ${type.simpleName}=" + names(type.members))
        println("functions ${type.simpleName}=" + names(type.memberFunctions))
    }
}
