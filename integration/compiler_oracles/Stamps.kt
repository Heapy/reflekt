package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.KClass

interface Signature {
    override fun equals(other: Any?): Boolean
    override fun hashCode(): Int
    override fun toString(): String
    fun toString(prefix: Int): String
}

interface Contract : Signature
abstract class Stamp : Signature
abstract class Batch : Stamp()
abstract class Declaration : Signature {
    abstract override fun equals(other: Any?): Boolean
    final override fun hashCode() = 19
    override fun toString() = "signed"
}

abstract class Subclass : Declaration()
class Card : Subclass(), Contract {
    override fun equals(other: Any?) = this === other
    override fun toString(prefix: Int) = "$prefix-card"
}

private fun invoke(method: KCallable<*>, receiver: Any, throughObject: Boolean = false): String {
    val equality = method.name == "equals"
    val overload = !equality && method.parameters.size == 2
    val args = when {
        equality -> arrayOf(receiver, receiver)
        overload -> arrayOf(receiver, 2)
        else -> arrayOf(receiver)
    }
    val bindings = method.parameters.zip(args).reversed().toMap()
    return try {
        method.callBy(bindings).toString()
    } catch (failure: IllegalArgumentException) {
        if (receiver is Card || throughObject && !overload) throw failure
        "rejected"
    }
}

private fun read(owner: KClass<*>, expected: String): String {
    val methods = owner.members.sortedBy { it.name + it.parameters.size }
    val flags = methods.joinToString("/") {
        (if (it.isAbstract) "A" else "") + (if (it.isOpen) "O" else "") + (if (it.isFinal) "F" else "")
    }
    val shape = if (flags == expected) "ok" else "unexpected:$flags"
    val card = Card()
    val throughObject = owner == Stamp::class || owner == Batch::class
    val calls = methods.joinToString(",") { "${invoke(it, card)}/${invoke(it, 7, throughObject)}" }
    return "$shape:$calls"
}

fun main() {
    val inherited = when (KotlinVersion.CURRENT.toString()) {
        "2.4.21" -> "A/A/A/A"
        "2.5.0" -> "O/O/O/A"
        else -> error("Unmeasured reflection line")
    }
    val rows = listOf(
        read(Signature::class, "A/A/A/A"), read(Contract::class, inherited),
        read(Stamp::class, inherited), read(Batch::class, inherited),
        read(Declaration::class, "A/F/O/A"), read(Subclass::class, "A/F/O/A"),
        read(Card::class, "O/F/O/O"),
    )
    println("stamps|" + rows.joinToString(";"))
}
