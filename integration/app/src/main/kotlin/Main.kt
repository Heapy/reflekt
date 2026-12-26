package demo

import org.jetbrains.reflekt.*
import shared.*
import kotlin.reflect.*
import kotlin.reflect.full.*

@Registered object Local : Handler { override fun handle() = "local" }
class Echo(val text: String) : Handler { override fun handle() = text }
data class User(val name: String, var age: Int = 42) {
    @Registered fun hello(prefix: String = "hi") = "$prefix $name"
}
class Empty(val message: String = "ok")
@Registered fun shout(value: String) = value.uppercase()

fun main() {
    val handlers = Reflekt.objects().withSuperType<Handler>().toList()
    println("handlers=" + handlers.map { it.objectInstance.handle() }.sorted().joinToString(","))
    check(Reflekt.objects().withAnnotations<Handler>(Registered::class).toSet().size == 2)
    val factories = Reflekt.classes().withSuperType<Handler>().constructors<(String) -> Handler>().toList()
    check(factories.single()("echo").handle() == "echo")
    check(Reflekt.functions().withAnnotations<(String) -> String>(Registered::class).toList().map { it("x") }.toSet() == setOf("[x]", "X"))
    check(SmartReflekt.classes<Any>().filter { it.isData }.resolve().any { it.kClass == User::class })
    val type: KClass<User> = Reflekt.classOf<User>()
    val constructor: KFunction<User> = type.primaryConstructor!!
    val user = constructor.callBy(mapOf(constructor.parameters.first() to "Ana"))
    check(user == User("Ana"))
    check(Reflekt.constructor<User, (String, Int) -> User>()("Bo", 3) == User("Bo", 3))
    check(Reflekt.createInstance<Empty>().message == "ok")
    check(Empty::class.createInstance().message == "ok")
    check(Reflekt.createInstance<User> { p -> if (p.name == "name") "Jo" else 10 } == User("Jo", 10))
    val age = Reflekt.properties<User>().single { it.name == "age" } as KMutableProperty1<User, *>
    age.setter.call(user, 8)
    check(age.get(user) == 8)
    val hello = Reflekt.methods<User>().withAnnotations(Registered::class).single()
    check(hello.callBy(mapOf(hello.instanceParameter!! to user)) == "hi Ana")
    check(Reflekt.constructors<User>().single().call("Bo", 3) == User("Bo", 3))
    check(User::class.isData && !User::class.isSealed && Local::class.objectInstance === Local)
}
