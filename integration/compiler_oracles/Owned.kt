package boundary

class Registry {
    val members = "orders"
    fun call(event: String): String = event
}

fun main() {
    val registry = Registry()
    val finalType = Registry::class.isFinal
    val owner = registry.members
    val result = registry.call("ready")
    kotlin.io.println("owned.registry|$finalType|$owner|$result|${message()}")
}

private fun message(): String? {
    val wrapped = java.lang.reflect.InvocationTargetException(IllegalStateException("offline"))
    return wrapped.cause?.message
}
