package cases

import kotlin.reflect.KClass
import kotlin.reflect.full.createInstance

private val constructionTrace = mutableListOf<String>()

private class PrivateOwner {
    companion object {
        init { constructionTrace += "initialize" }
    }
    init { constructionTrace += "private" }

    // Only the class that declares the constructor controls JVM access to it.
    class PublicNested {
        init { constructionTrace += "public nested" }
    }
}

private fun creation(block: () -> Any): String = runCatching(block).fold({ "created" }) { failure ->
    // Full adds one access wrapper. Indexed calls expose the JVM exception directly.
    val error = if (failure.javaClass.name == "kotlin.reflect.full.IllegalCallableAccessException") {
        checkNotNull(failure.cause).also { check(it is IllegalAccessException) }
    } else failure
    check(error.cause == null)
    error.javaClass.simpleName
}

private fun dynamicCreation(type: KClass<*>): String = creation { type.createInstance() }

class PrivateContainer {
    private class Nested(val text: String = "default".also { constructionTrace += it }) {
        init { constructionTrace += "nested" }
    }

    fun literal() = creation { Nested::class.createInstance() }
    fun dynamic() = dynamicCreation(Nested::class)
}

fun comparePrivateConstruction() {
    val host = PrivateContainer()
    constructionTrace.clear()
    val literals = listOf(creation { PrivateOwner::class.createInstance() }, host.literal(),
        creation { PrivateOwner.PublicNested::class.createInstance() })
    println("case private-literals " + listOf(literals, constructionTrace))
    constructionTrace.clear()
    val dynamic = listOf(dynamicCreation(PrivateOwner::class), host.dynamic())
    println("private dynamic " + listOf(dynamic, constructionTrace))

    val events = HiddenJava.Trace.events
    val java = listOf(creation { HiddenJava::class.createInstance() },
        creation { HiddenJava.PublicNested::class.createInstance() })
    println("case java-literals " + listOf(java, events))
    events.clear()
    val unindexed = listOf(dynamicCreation(HiddenJava::class), dynamicCreation(HiddenJava.PublicNested::class),
        creation { HiddenJava.PrivateConstructor::class.createInstance() })
    println("java unindexed " + listOf(unindexed, events))
}
