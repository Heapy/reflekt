package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KFunction
import kotlin.reflect.KParameter
import kotlin.reflect.full.declaredMemberExtensionFunctions
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.primaryConstructor

object Limits {
    const val DEFAULT = 7
    val current = DEFAULT
}

@JvmInline value class Attempts(val count: Int)

interface Base {
    fun inherited(name: String = "default") = name
    fun accept(retry: Int = 0): Boolean = retry == 0
}

abstract class Actions(val key: String) : Base {
    lateinit var tag: String
    override fun accept(retry: Int): Boolean = retry < 2
    abstract fun dispatch()
    protected open fun receive(priority: Int = 0, vararg labels: String) = priority + labels.size
    fun retry(start: Attempts = Attempts(1), limit: Attempts? = null) = start.count < (limit?.count ?: 2)
    internal infix fun emit(id: Int) = id
    private operator fun get(id: Int) = id
    inline fun submit(block: () -> String) = block()
    external fun nativeCall(): Int
    suspend fun waitFor(): String = key
    fun String.route() = this + key
}

class UserActions(key: String) : Actions(key) {
    constructor() : this("anonymous")
    override fun dispatch() = Unit
}

private fun details(function: KFunction<*>) = buildList {
    if (function.isAbstract) add("abstract")
    if (function.isOpen) add("open")
    if (function.isFinal) add("final")
    if (function.isInline) add("inline")
    if (function.isExternal) add("external")
    if (function.isInfix) add("infix")
    if (function.isOperator) add("operator")
    if (function.isSuspend) add("suspend")
}

private fun inspect(type: KClass<*>, limits: KClass<*>, owner: KClass<*>) {
    val functions = type.declaredMemberFunctions.sortedBy { it.name }
    val shape = functions.map { "${it.name}:${it.visibility}:${details(it)}" }
    val parameters = functions.flatMap { it.parameters }.filter { it.kind == KParameter.Kind.VALUE }
        .map { "${it.name}:${it.isOptional}:${it.isVararg}" }
    val extensions = type.declaredMemberExtensionFunctions.map { it.name }.sorted()
    val fields = (type.declaredMemberProperties + limits.declaredMemberProperties)
        .map { "${it.name}:${it.isConst}:${it.isLateinit}" }.sorted()
    val primary = owner.primaryConstructor?.parameters?.map { it.name }
    println("actions.registry|$shape|$parameters|$extensions|$fields|$primary")
}

fun main() = inspect(Actions::class, Limits::class, UserActions::class)
