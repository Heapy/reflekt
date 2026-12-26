package lite

import kotlinx.reflect.lite.jvm.javaConstructor
import kotlinx.reflect.lite.jvm.javaField
import kotlinx.reflect.lite.jvm.javaSetter
import kotlinx.reflect.lite.jvm.javaGetter
import kotlinx.reflect.lite.jvm.javaMethod
import kotlinx.reflect.lite.jvm.javaType
import kotlinx.reflect.lite.KFunction
import kotlinx.reflect.lite.KClass
import kotlinx.reflect.lite.KMutableProperty1
import kotlinx.reflect.lite.full.primaryConstructor
import kotlinx.reflect.lite.jvm.java as asJava
import kotlinx.reflect.lite.jvm.kotlin as asLite

data class Item(val name: String, var count: Int = 3) {
    fun format(prefix: String = ">") = prefix + name + count
}

fun literal() = Item::class.java.asLite.isData
fun dynamic(type: Class<Item>): KClass<Item> = type.asLite

@Suppress("UNCHECKED_CAST")
fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    val type = dynamic(Item::class.java)
    check(literal() && type.isData && type.isFinal)
    check(type.asJava == Item::class.java)
    val constructor = type.primaryConstructor!!
    val item = constructor.callBy(mapOf(constructor.parameters.first() to "A"))
    val count = type.members.single { it.name == "count" } as KMutableProperty1<Item, Int>
    count.set(item, 7)
    check(count.get(item) == 7)
    val method = type.members.single { it.name == "format" }
    check(method.call(item, "!") == "!A7")
    println("lite ${type.qualifiedName} ${constructor.parameters.map { it.name }} ${method.callBy(mapOf(method.parameters.first() to item))}")
    check(constructor.javaConstructor?.declaringClass == Item::class.java)
    check(count.javaField?.name == "count")
    check(count.javaGetter?.name == "getCount" && count.javaSetter?.name == "setCount")
    check((method as KFunction<*>).javaMethod?.name == "format")
    check(method.returnType.javaType == String::class.java)
    check(String::class.java.asLite.simpleName == "String")
}
