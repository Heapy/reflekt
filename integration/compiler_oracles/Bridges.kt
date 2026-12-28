package boundary

import kotlin.reflect.KClass
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties

object Settings {
    const val BASE = 6
    @JvmStatic fun offset(value: Int = BASE) = value
}

open class Defaults {
    open fun amount(n: Int = 8): Int = n
}

class Engine : Defaults() {
    override fun amount(n: Int) = n + 4
    fun <T> loose(item: T) = item
    fun <T : Number> number(item: T) = item
    fun <T> bounded(item: T): T where T : CharSequence, T : Comparable<T> = item
    operator fun get(n: Short) = n.toInt()
    infix fun scale(factor: Double) = 2 * factor
    fun single(n: Float) = n
    inline fun render(block: () -> String) = block()
    external fun nativeFlag(): String
}

fun main() {
    val subject = Engine()
    val members = Engine::class.declaredMemberFunctions.associateBy { it.name }
    val flags = members.values.filter { it.isInline || it.isOperator || it.isInfix || it.isExternal }.map { it.name }.sorted()
    val bounded = members.getValue("bounded")
    val upper = bounded.typeParameters.single().upperBounds.map { (it.classifier as KClass<*>).simpleName!! }.sorted()
    val generic = listOf(members.getValue("loose").call(subject, null), members.getValue("number").call(subject, 6),
        bounded.call(subject, "two"))
    val numeric = listOf(members.getValue("get").call(subject, 3.toByte()), members.getValue("scale").call(subject, 4L),
        members.getValue("single").call(subject, 5))
    val inherited = members.getValue("amount")
    val optional = inherited.parameters.last().isOptional
    val value = inherited.callBy(mapOf(inherited.parameters.first() to subject))
    val static = Settings::class.declaredMemberFunctions.single()
    val default = static.callBy(mapOf(static.parameters.first() to Settings))
    val constant = Settings::class.declaredMemberProperties.single().isConst
    println("method.bridges|$flags|$upper|$generic|$numeric|$optional:$value|$default:$constant")
}
