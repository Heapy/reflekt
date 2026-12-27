package lite

import kotlinx.reflect.lite.KMutableProperty1
import kotlinx.reflect.lite.jvm.kotlin as asLite

class MutableCart {
    var items: MutableList<String> = mutableListOf()
        set(value) {
            field = value
            writes++
        }
    var writes = 0
}

fun compareCollectionWrites() {
    val property = MutableCart::class.java.asLite.members.single { it.name == "items" }
        as KMutableProperty1<MutableCart, Any?>
    check(property.javaClass.name.startsWith("io.heapy.reflekt.lite.") == System.getProperty("expectIndexed").toBoolean())
    fun result(action: () -> Unit) = runCatching(action).fold(
        { "ok" }, { it.javaClass.simpleName + "/" + it.cause?.javaClass?.simpleName },
    )
    for (argument in listOf(emptyList<String>(), listOf("a"), mutableListOf("b"), null, "wrong")) {
        val target = MutableCart()
        println("lite jvmSetter " + listOf(
            result { property.set(target, argument) }, target.items === argument, target.writes,
            result { property.setter.call(target, argument) }, target.items === argument, target.writes,
        ))
    }
}
