package lite

import kotlinx.reflect.lite.jvm.kotlinFunction
import kotlinx.reflect.lite.jvm.kotlinProperty
import kotlinx.reflect.lite.jvm.kotlinPackage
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
import kotlinx.reflect.lite.full.callSuspend
import kotlinx.reflect.lite.full.isAccessible
import kotlinx.reflect.lite.jvm.java as asJava
import kotlinx.reflect.lite.jvm.kotlin as asLite

data class Item(val name: String, var count: Int = 3) {
    suspend fun delayed(prefix: String) = kotlin.coroutines.suspendCoroutine<String> { continuation ->
        Thread { continuation.resumeWith(Result.success(format(prefix))) }.start()
    }
    private fun hidden() = name
    fun format(prefix: String = ">") = prefix + name + count
}

class PublicApi(val number: Int) {
    fun plus(delta: Int = 7) = number + delta
}

fun literal() = Item::class.java.asLite.isData
fun dynamic(type: Class<Item>): KClass<Item> = type.asLite

@Suppress("UNCHECKED_CAST")
suspend fun main() {
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    val expected = System.getProperty("expectIndexed").toBoolean()
    if (expected) {
        val public = PublicApi::class.java.asLite
        check(public.constructors === public.constructors)
        check(public.members === public.members)
        check(runCatching { (public.members as MutableCollection<*>).clear() }.isFailure)
        val add = public.members.single { it.name == "plus" }
        check(add.callBy(mapOf(add.parameters.first() to PublicApi(2))) == 9)
    }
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
    val delayed = type.members.single { it.name == "delayed" }
    val hidden = type.members.single { it.name == "hidden" }
    check(runCatching { hidden.call(item) }.isFailure)
    hidden.isAccessible = true
    check(hidden.isAccessible && hidden.call(item) == "A")
    if (expected) {
        val other = type.members.single { it.name == "hidden" }
        check(!other.isAccessible && runCatching { other.call(item) }.exceptionOrNull() is IllegalAccessException)
    }
    hidden.isAccessible = false
    check(runCatching { hidden.call(item) }.isFailure)
    method.isAccessible = true
    check(method.isAccessible)
    method.isAccessible = false
    println("lite suspend ${delayed.callSuspend(item, "~")} ${method.callSuspend(item, "*")}")
    println("lite ${type.qualifiedName} ${constructor.parameters.map { it.name }} ${method.callBy(mapOf(method.parameters.first() to item))}")
    check(constructor.javaConstructor?.declaringClass == Item::class.java)
    check(count.javaField?.name == "count")
    check(count.javaGetter?.name == "getCount" && count.javaSetter?.name == "setCount")
    check((method as KFunction<*>).javaMethod?.name == "format")
    check(method.returnType.javaType == String::class.java)
    check(constructor.javaConstructor!!.kotlinFunction!!.call("B", 2) == Item("B", 2))
    check(count.javaField!!.kotlinProperty!!.call(item) == 7)
    check(method.javaMethod!!.kotlinFunction!!.call(item, "=") == "=A7")
    val facade = Class.forName("lite.ToolsKt").kotlinPackage
    val prefix = facade.members.single { it.name == "prefix" } as KFunction<*>
    check(prefix.javaMethod?.name == "prefix")
    for (handle in listOf(type, constructor, count, method, delayed, hidden, facade, prefix,
        constructor.javaConstructor!!.kotlinFunction!!, count.javaField!!.kotlinProperty!!,
        method.javaMethod!!.kotlinFunction!!, prefix.javaMethod!!.kotlinFunction!!)) {
        check(handle.javaClass.name.startsWith("io.heapy.reflekt.") == expected) { handle.javaClass.name }
    }
    println("lite package ${prefix.callBy(mapOf(prefix.parameters.first() to "Ada"))}")
    check(String::class.java.asLite.simpleName == "String")
}
