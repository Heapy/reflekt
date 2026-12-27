package lite

import kotlinx.reflect.lite.KProperty1
import kotlinx.reflect.lite.jvm.kotlin as asLite
import kotlinx.reflect.lite.full.callSuspend

class Raised(val error: Throwable) {
    var count = 0
    fun sync(): String { count++; throw error }
    fun defaulted(flag: Int = 0): Int { count += flag + 1; throw error }
    suspend fun async(): String { count++; throw error }
    val property: String get() { count++; throw error }
}

private class ArtificialError : VirtualMachineError()

suspend fun compareTargetErrors() {
    val type = Raised::class.java.asLite
    val sync = type.members.single { it.name == "sync" }
    val default = type.members.single { it.name == "defaulted" }
    val slot = default.parameters.first()
    val async = type.members.single { it.name == "async" }
    val prop = type.members.single { it.name == "property" } as KProperty1<Raised, *>
    for (error in listOf(
        AssertionError(), LinkageError(), NoClassDefFoundError(), ExceptionInInitializerError(),
        ArtificialError(), ThreadDeath(),
    )) {
        val target = Raised(error)
        suspend fun failure(call: suspend () -> Any?): String {
            val value = checkNotNull(runCatching { call() }.exceptionOrNull())
            return when {
                value === error -> "unwrapped"
                value.cause === error -> value.javaClass.simpleName
                else -> "lost"
            }
        }
        val caught = listOf(
            failure { sync.call(target) },
            failure { default.callBy(mapOf(slot to target)) },
            failure { async.callSuspend(target) },
            failure { prop.get(target) },
        )
        println("lite target-error ${error.javaClass.simpleName} $caught ${target.count}")
    }
}

annotation class Token
enum class Ordinary { A, B }
enum class Specialized {
    A { override fun number() = 1 },
    B;
    open fun number() = 0
}
enum class AbstractEnum {
    A { override fun number() = 2 };
    abstract fun number(): Int
}

fun modality() {
    fun checkLabel(type: kotlinx.reflect.lite.KClass<*>) = listOf(type.isAbstract, type.isFinal, type.isOpen)
    println("lite modality " + listOf(Token::class, Ordinary::class, Specialized::class, AbstractEnum::class).map { checkLabel(it.java.asLite) })
    println("lite literal-modality " + listOf(
        Token::class.java.asLite.isAbstract, Token::class.java.asLite.isFinal, Token::class.java.asLite.isOpen,
        Ordinary::class.java.asLite.isAbstract, Ordinary::class.java.asLite.isFinal, Ordinary::class.java.asLite.isOpen,
        Specialized::class.java.asLite.isAbstract, Specialized::class.java.asLite.isFinal, Specialized::class.java.asLite.isOpen,
        AbstractEnum::class.java.asLite.isAbstract, AbstractEnum::class.java.asLite.isFinal, AbstractEnum::class.java.asLite.isOpen,
    ))
}
