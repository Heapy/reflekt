package demo

import io.heapy.reflekt.*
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
    rejectedCalls(ReifiedProperty::class, full = true)
    inheritedFailures(full = true)
    check(staticReflection())
    dynamicChecks()
    genericMembers()
    genericMethodChecks()
    callableChecks()
    compareReflection()
    checkIncrementalMembers()
    val payload = Reflekt.findClass("shared.Payload")
    val label = payload?.let { type ->
        val instance = type.constructors.single().callBy(emptyMap())
        type.members.single { it.name == "label" }.call(instance)
    }
    println("payload=$label")
    check(indexedObjects().containsAll(listOf("local", "remote")))
    check(shared.Handler::class in Reflekt.types())
    check(SmartReflekt.functions<(String) -> String>().filter { it.name == "shout" }.resolve().single()("ok") == "OK")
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

class Hidden(private val secret: String) {
    fun publicValue() = secret
}

fun dynamicChecks() {
    val hidden = Hidden::class.memberProperties
    check(hidden.single().visibility == KVisibility.PRIVATE)
    val dynamic: KClass<*> = User::class
    check(dynamic.constructors.single().parameters.map { it.name } == listOf("name", "age"))
    check(Reflekt.createInstance<User>(mapOf("name" to "May")) == User("May"))
    check(Reflekt.createInstance<User> { if (it.name == "name") "Lee" else Reflekt.UseDefault } == User("Lee"))
}

fun checkIncrementalMembers() {
    val type: KClass<*> = Changing::class
    val literal = Changing::class.annotations.filterIsInstance<Info>().singleOrNull()?.value
    check(literal == type.annotations.filterIsInstance<Info>().singleOrNull()?.value) { "Stale class annotation: $literal" }
    println("annotation=$literal")
    val expected = type.declaredMemberProperties.map { it.name }.toSet()
    val actual = Changing::class.declaredMemberProperties.map { it.name }.toSet()
    println("properties=" + actual.sorted().joinToString(","))
    check(expected == actual) { "Stale member list: expected $expected, found $actual" }
}

fun compareReflection() {
    val type: KClass<*> = Change.Insert::class
    val specific: KClass<*> = Specific::class
    check(Specific::class.allSupertypes.toSet() == specific.allSupertypes.toSet())
    check(Change.Insert::class.superclasses.toSet() == type.superclasses.toSet()) { "IR ${Change.Insert::class.superclasses} vs reflect ${type.superclasses}" }
    check(Change.Insert::class.allSuperclasses.toSet() == type.allSuperclasses.toSet())
    val marked: KClass<*> = Marked::class
    check(Marked::class.annotations == marked.annotations)
    val user: KClass<*> = User::class
    check(User::class.members.map { it.name }.sorted() == user.members.map { it.name }.sorted())
}
