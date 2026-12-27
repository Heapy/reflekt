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
        check(indexedObjects() == listOf("local", "remote"))
        check(Reflekt.createInstance<User>(mapOf("name" to "Ada")) == User("Ada"))
        contextualWelcome()
        val body = runCatching { ClosedBody::class.createInstance() }.exceptionOrNull()
        check(body is java.lang.reflect.InvocationTargetException && body.targetException === silent)
        check(runCatching { ClosedFailure::class.createInstance() }.exceptionOrNull() === silent)
        check(runCatching { ClosedFailure::class.createInstance() }.exceptionOrNull() is NoClassDefFoundError)
        fun indexed(type: KClass<*>) = runCatching { type.constructors.single().call() }.exceptionOrNull()
        val viaHandle = indexed(ClosedBody::class)
        check(viaHandle is java.lang.reflect.InvocationTargetException && viaHandle.targetException === silent)
        check(indexed(ClosedIndexedFailure::class) === silent)
        check(indexed(ClosedIndexedFailure::class) is NoClassDefFoundError)
        examples.checkClosedConsumers()
        println("Linked registry OK")
    }
}

private val silent = object : Error("silent", null, false, false) {}

class ClosedBody {
    init { throw silent }
}

class ClosedFailure {
    companion object { init { throw silent } }
}

class ClosedIndexedFailure {
    companion object { init { throw silent } }
}
