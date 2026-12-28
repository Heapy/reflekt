package demo

import io.heapy.reflekt.*
import io.heapy.reflekt.index.installReflektIndex
import kotlin.reflect.KClass
import kotlin.reflect.full.createInstance

object Closed {
    @JvmStatic fun main(args: Array<String>) {
        check(runCatching { installReflektIndex() }.isFailure)
        check(Reflekt.findClass("shared.Remote") == shared.Remote::class)
        val user = requireNotNull(Reflekt.findClass("demo.User"))
        check(user.isData && user.constructors.single().call("Ada", 42) == User("Ada"))
        packageQueries()
        check(indexedObjects() == listOf("local", "remote"))
        check(Reflekt.createInstance<User>(mapOf("name" to "Ada")) == User("Ada"))
        contextualWelcome()
        val body = runCatching { ClosedBody::class.createInstance() }.exceptionOrNull()
        check(body is java.lang.reflect.InvocationTargetException && body.targetException === silent)
        val source: () -> ClosedBody = ::ClosedBody
        check(runCatching { source() }.exceptionOrNull() === silent)
        val bodyFactory = Reflekt.constructor<ClosedBody, () -> ClosedBody>()
        val viaFactory = runCatching { bodyFactory() }.exceptionOrNull()
        check(viaFactory is java.lang.reflect.InvocationTargetException && viaFactory.targetException === silent)
        check(runCatching { ClosedFailure::class.createInstance() }.exceptionOrNull() === silent)
        check(runCatching { ClosedFailure::class.createInstance() }.exceptionOrNull() is NoClassDefFoundError)
        fun indexed(type: KClass<*>) = runCatching { type.constructors.single().call() }.exceptionOrNull()
        val viaHandle = indexed(ClosedBody::class)
        check(viaHandle is java.lang.reflect.InvocationTargetException && viaHandle.targetException === silent)
        // Repeat at the same DEX instruction. A second allocation site can mask a failed owner.
        checkInitialization("indexed") { indexed(ClosedIndexedFailure::class) }
        checkInitialization("literal") { runCatching { ClosedLiteralFailure::class.createInstance() }.exceptionOrNull() }
        val factory = Reflekt.constructor<ClosedFactoryFailure, () -> ClosedFactoryFailure>()
        checkInitialization("factory") { runCatching { factory() }.exceptionOrNull() }
        check(initializations == 3 && defaultCalls == 0 && bodies == 0)
        examples.checkClosedConsumers()
        println("Linked registry OK")
    }
}

private fun packageQueries() {
    val types = Reflekt.inPackage("demo")
    check(User::class in types && shared.Remote::class !in types)
    val classes = Reflekt.classes().withSuperType<Any>().inPackage("demo").toList()
    check(classes.any { it.kClass == User::class } && classes.none { it.kClass == examples.Account::class })
    val methods = Reflekt.methods().declaredIn(User::class).named("hello")
    check(methods.inPackage("demo").toList().size == 1 && methods.inPackage("shared").toList().isEmpty())
    val properties = Reflekt.properties().declaredIn(User::class).named("name")
    check(properties.inPackage("demo").toList().size == 1 && properties.inPackage("shared").toList().isEmpty())
    println("Package queries OK")
}

private val silent = object : Error("silent", null, false, false) {}

class ClosedBody {
    init { throw silent }
}

class ClosedFailure {
    companion object { init { throw silent } }
}

private var initializations = 0
private var defaultCalls = 0
private var bodies = 0

private fun failOwner(): Nothing {
    initializations++
    throw silent
}

private fun checkInitialization(path: String, run: () -> Throwable?) {
    repeat(4) { number ->
        val error = run()
        check(if (number == 0) error === silent else error is NoClassDefFoundError) {
            "$path attempt ${number + 1} returned $error after $bodies constructor bodies"
        }
    }
}

class ClosedIndexedFailure {
    companion object { init { failOwner() } }
    init { bodies++ }
}

class ClosedLiteralFailure(val number: Int = ++defaultCalls) {
    companion object { init { failOwner() } }
    init { bodies++ }
}

class ClosedFactoryFailure {
    companion object { init { failOwner() } }
    init { bodies++ }
}
