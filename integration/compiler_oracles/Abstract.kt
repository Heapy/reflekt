package boundary

import kotlin.reflect.KClass
import kotlin.reflect.full.createInstance

abstract class OpenCtor public constructor()
abstract class ClosedCtor protected constructor()
abstract class Optional public constructor(val n: Int = 9)
abstract class Required public constructor(val n: Int)
sealed class Root
fun interface Task { fun run() }
@JvmInline value class Key(val value: String)
open class Holder {
    companion object {}
    inner class Item
}
data class Record(val id: Int)

private fun attempt(type: KClass<*>, oracle: Boolean): String {
    val failure = runCatching { type.createInstance() }.exceptionOrNull() ?: return "constructed"
    // Full wraps access denial. Verify both the adapter-specific type and the underlying cause.
    if (oracle && failure.javaClass.name == "kotlin.reflect.full.IllegalCallableAccessException" &&
        failure.cause is IllegalAccessException) return "denied"
    if (!oracle && failure is IllegalAccessException) return "denied"
    return when (failure) {
        is InstantiationException -> "abstract"
        is IllegalArgumentException -> "required"
        else -> throw failure
    }
}

private fun flags(type: KClass<*>): String = buildList {
    if (type.isAbstract) add("abstract")
    if (type.isSealed) add("sealed")
    if (type.isFinal) add("final")
    if (type.isOpen) add("open")
    if (type.isFun) add("fun")
    if (type.isValue) add("value")
    if (type.isInner) add("inner")
    if (type.isCompanion) add("companion")
    if (type.isData) add("data")
}.joinToString(" ")

fun main(args: Array<String>) {
    val owners = listOf(OpenCtor::class, ClosedCtor::class, Optional::class, Required::class, Root::class)
    val outcomes = owners.map { attempt(it, args.single() == "oracle") }
    val kinds = listOf(OpenCtor::class, ClosedCtor::class, Optional::class, Required::class,
        Root::class, Task::class, Key::class, Holder.Item::class, Holder::class,
        Holder.Companion::class, Record::class).map(::flags)
    println("class.creation|$outcomes|$kinds")
}
