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
    fun greet(who: String? = "guest") = who ?: "explicit null"
    fun echo(value: Int) = value
    fun echo(value: String) = value
}

interface FirstMarker
interface SecondMarker : FirstMarker
class SingleMarker : FirstMarker
class ExplicitLast : FirstMarker, Any()
class ExplicitFirst : Any(), FirstMarker
class MoreMarkers : FirstMarker, SecondMarker
open class RealParent
class MixedParent : FirstMarker, RealParent()

private fun compareParents() {
    val parents = listOf(Item::class.java, FirstMarker::class.java, SecondMarker::class.java,
        SingleMarker::class.java, MoreMarkers::class.java, MixedParent::class.java,
        ExplicitLast::class.java, ExplicitFirst::class.java)
    for (type in parents) {
        val names = type.asLite.supertypes.map { (it.classifier as KClass<*>).simpleName }
        println("lite direct-parents ${type.simpleName} $names")
    }
}

fun literal() = Item::class.java.asLite.isData
fun dynamic(type: Class<Item>): KClass<Item> = type.asLite

@Suppress("UNCHECKED_CAST")
suspend fun main() {
    compareParents()
    compareTargetErrors()
    compareLiteNumberBounds()
    modality()
    compareSuspendAccessors()
    compareLiteContexts()
    compareArgumentReads()
    compareCollectionWrites()
    val jars = System.getProperty("java.class.path").split(java.io.File.pathSeparator).map { java.io.File(it).name }
    check(jars.none { it.startsWith("kotlin-reflect-") || it.startsWith("reflekt-fallback-") })
    println("Lite classpath $jars")
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    val expected = System.getProperty("expectIndexed").toBoolean()
    compareLiteValueArguments(expected)
    lite.suspendresults.compareLiteSuspendResults(expected)
    compareReturnTypes(expected)
    liteInvocationErrors(expected)
    compareAccessorHandles(expected)
    compareDirectAccess()
    compareMethodHandles(expected)
    val public = PublicApi::class.java.asLite
    val handles = public.members.toList()
    check(names(handles) == labels(handles) && keys(handles) == slots(handles))
    check(classes(listOf(public)) == flags(listOf(public)))
    val instance = PublicApi(2)
    var calls = 0
    fun source(): KClass<PublicApi> = public.also { calls++ }
    fun argument() = 5.also { calls += 10 }
    fun failure(block: () -> Any?) = runCatching(block).exceptionOrNull()?.let { it::class.simpleName }
    val missing = failure { source().members.single { it.name == "missing" }.call(argument()) }
    val ambiguous = failure { source().members.single { it.name == "echo" }.call(argument()) }
    val sum = source().members.single { it.name == "plus" }.call(instance, argument())
    println("lite evaluation " + listOf(missing, ambiguous, sum, calls))
    check(runCatching { public.members.single { it.name == "missing" } }.exceptionOrNull() is NoSuchElementException)
    check(runCatching { public.members.single { it.name == "echo" } }.exceptionOrNull() is IllegalArgumentException)
    var visited = 0
    public.members.single { visited++; it.name == "number" }
    check(visited == public.members.size)
    val greet = public.members.single { it.name == "greet" }
    kotlinx.reflect.lite.jvm.userExtension(greet as KFunction<String>)
    val sameMethod = public.members.single { it.name == "greet" }
    greet.isAccessible = true
    println("lite publicAccess " + listOf(greet.isAccessible, sameMethod.isAccessible, greet == sameMethod))
    greet.isAccessible = false
    check(!greet.isAccessible)
    val (receiver, who) = greet.parameters
    val args = mapOf(who to null, receiver to instance)
    check(greet.callBy(mapOf(receiver to instance)) == "guest")
    check(greet.callBy(args) == "explicit null" && greet.callBy(args) == "explicit null")
    check(greet.callBy(mapOf(who to "Ada", receiver to instance)) == "Ada")
    check(runCatching { greet.callBy(emptyMap()) }.isFailure)
    if (expected) {
        check(public.constructors === public.constructors)
        check(public.members === public.members)
        check(runCatching { (public.members as MutableCollection<*>).clear() }.isFailure)
        check(greet.parameters === greet.parameters)
        check(runCatching { (greet.parameters as MutableList<*>).clear() }.isFailure)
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
    val hiddenArgs = mapOf(hidden.parameters.single() to item)
    check(runCatching { hidden.callBy(hiddenArgs) }.isFailure)
    hidden.isAccessible = true
    check(hidden.isAccessible && hidden.call(item) == "A")
    check(hidden.callBy(hiddenArgs) == "A")
    if (expected) {
        val other = type.members.single { it.name == "hidden" }
        check(!other.isAccessible && runCatching { other.call(item) }.exceptionOrNull() is IllegalAccessException)
    }
    hidden.isAccessible = false
    check(runCatching { hidden.call(item) }.isFailure)
    check(runCatching { hidden.callBy(hiddenArgs) }.isFailure)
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
