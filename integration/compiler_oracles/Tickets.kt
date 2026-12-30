package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.full.declaredMembers

interface Meter<T> {
    val current: T
    fun read(): T
    fun plus(value: T): T
}

class Ticket(private val digits: String) : Number(), CharSequence, Meter<Int> {
    override val current get() = digits.toInt()
    override fun read(): Int = current
    override fun plus(value: Int): Int = current + value
    override val length get() = digits.length
    override fun get(index: Int) = digits[index]
    override fun subSequence(startIndex: Int, endIndex: Int) = digits.subSequence(startIndex, endIndex)
    override fun toByte() = current.toByte()
    override fun toShort() = current.toShort()
    override fun toInt() = current
    override fun toLong() = current.toLong()
    override fun toFloat() = current.toFloat()
    override fun toDouble() = current.toDouble()
}

class Ring {
    inner class Token(val index: Int)
}

private fun read(owner: KClass<*>, inner: KClass<*>): String {
    val direct = listOf<KCallable<*>>(
        Ticket::current, Ticket::read, Ticket::plus, Ticket::length, Ticket::get, Ticket::toByte,
        Ticket::toShort, Ticket::toInt, Ticket::toLong, Ticket::toFloat, Ticket::toDouble, Ring::Token,
    )
    val indexed = owner.declaredMembers + inner.constructors
    val entries = indexed.associateWith { it.name }
    val missing = direct.filter { key ->
        entries[key] != key.name || indexed.none { it == key && key == it && it.hashCode() == key.hashCode() }
    }.map { it.name }
    val methods = indexed.associateBy { it.name }
    val ticket = Ticket("42")
    val values = listOf("current", "read", "length", "toInt").map { methods.getValue(it).call(ticket) }
    val digit = methods.getValue("get").call(ticket, 1)
    val next = methods.getValue("plus").call(ticket, 3)
    val token = inner.constructors.single().call(Ring(), 7) as Ring.Token
    return "$missing|$values|$digit|$next|${token.index}"
}

fun main() {
    println("ticket|${read(Ticket::class, Ring.Token::class)}")
}
