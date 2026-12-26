package demo

import kotlin.reflect.*
import kotlin.reflect.full.*
import org.jetbrains.reflekt.*
import shared.Registered

class Defaults(val id: String, val label: String = id.uppercase(), val count: Int = label.length)

@Suppress("UNCHECKED_CAST")
fun indexedReflection() {
    val type: KClass<User> = Reflekt.classOf<User>()
    val ctor = type.constructors.single()
    check(type.isData && type.isFinal && !type.isOpen)
    check(ctor.parameters.map { it.name } == listOf("name", "age"))
    check(ctor.parameters.last().isOptional && ctor.parameters.last().type == typeOf<Int>())
    check(ctor.call("Ana", 5) == User("Ana", 5))
    val user = ctor.callBy(mapOf(ctor.parameters.first() to "Ana"))
    check(user == User("Ana"))
    check(type.primaryConstructor!!.callByName(mapOf("name" to "Ana")) == user)
    check(Reflekt.createInstance<User>(mapOf("name" to "Ana")) == user)
    check(Reflekt.createInstance<User> { if (it.name == "name") "Ana" else Reflekt.UseDefault } == user)
    check(Reflekt.createInstance<Defaults>(mapOf("id" to "xy", "count" to 7)).label == "XY")
    check(Reflekt.createInstance<Defaults>(mapOf("id" to "xy", "label" to "abc")).count == 3)
    check(runCatching { ctor.callBy(emptyMap()) }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { ctor.call("Ana") }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { ctor.callByName(mapOf("bad" to 1)) }.exceptionOrNull() is IllegalArgumentException)
    val greet = type.members.single { it.name == "hello" }
    check(greet.annotations.single() is Registered)
    check(greet.call(user, "hello") == "hello Ana")
    check(greet.callBy(mapOf(greet.parameters.first() to user)) == "hi Ana")
    check(greet.instanceParameter == greet.parameters.first())
    check(greet.findParameterByName("prefix") == greet.valueParameters.single())
    check(type.declaredMemberFunctions.any { it.name == "hello" })
    val age = type.memberProperties.single { it.name == "age" } as KMutableProperty1<User, Int>
    age.setter.call(user, 8)
    check(age.get(user) == 8 && age.call(user) == 8)
    check(User::class.primaryConstructor!!.call("Bo", 3) == User("Bo", 3))
    check(Reflekt.methods<User>().withAnnotations(Registered::class).single().call(user, "yo") == "yo Ana")
    val discovered = Reflekt.classes().withSuperType<Any>().toList().single { it.kClass == User::class }
    check(discovered.members.single { it.name == "hello" }.call(user, "ok") == "ok Ana")
    val marked = Reflekt.types().single { it == Marked::class }
    check(marked.annotations.single() == Info("test"))
    val change: KClass<*> = Change::class
    check(change.companionObjectInstance === Change.Companion)
    check(change.sealedSubclasses.toSet() == setOf(Change.Insert::class, Change.Delete::class))
}
