package demo

import kotlin.reflect.*
import kotlin.reflect.full.*
import org.jetbrains.reflekt.*
import shared.Registered

class Defaults(val id: String, val label: String = id.uppercase(), val count: Int = label.length)

@Suppress("UNCHECKED_CAST")
fun indexedReflection() {
    callableChecks()
    lookupChecks()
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

class Optional(val text: String? = "ok") {
    fun join(prefix: String = text ?: "-", vararg values: String) = prefix + values.joinToString()
    fun sum(vararg values: Int): Int = values.sum()
    lateinit var tag: String
}

fun format(text: String, prefix: String = "> ") = prefix + text

@Suppress("UNCHECKED_CAST")
fun callableChecks() {
    val user = User("Ana")
    val copy = user::copy
    check(copy.parameters.map { it.name } == listOf("name", "age"))
    check(copy.callByName(mapOf("age" to 13)) == User("Ana", 13))
    check(copy.callBy(mapOf(copy.parameters.last() to 20)) == User("Ana", 20))
    check(::format.callByName(mapOf("text" to "Ada")) == "> Ada")
    check(shared.Remote::handle.call() == "remote")
    val optional = Reflekt.createInstance<Optional>(mapOf("text" to null))
    check(optional.text == null)
    val join = Optional::class.memberFunctions.single { it.name == "join" }
    check(join.callBy(mapOf(join.instanceParameter!! to optional)) == "-")
    val sum = Optional::class.memberFunctions.single { it.name == "sum" }
    check(sum.callBy(mapOf(sum.instanceParameter!! to optional)) == 0)
    val tag = Optional::class.memberProperties.single { it.name == "tag" } as KMutableProperty1<Optional, String>
    check(tag.isLateinit && !tag.isConst)
    tag.setter.call(optional, "a")
    check(tag.getter.call(optional) == "a")
    val type: KClass<User> = User::class
    check(type.cast(user) === user && type.safeCast(0) == null)
    check(type.isSubclassOf(Any::class) && Any::class.isSuperclassOf(type))
    val marked: KClass<*> = Marked::class
    check(marked.findAnnotation<Info>()?.value == "test")
    check(marked.hasAnnotation<Info>())
}

fun lookupChecks() {
    check(Reflekt.findClass("demo.Change.Insert") == Change.Insert::class)
    check(Reflekt.findClass("missing") == null)
    check(Reflekt.inPackage("demo").containsAll(listOf(User::class, Change.Insert::class)))
    check(Reflekt.inPackage("demo.Change").isEmpty())
    check(Reflekt.subtypesOf(shared.Handler::class).toSet() == setOf(Echo::class, Local::class, shared.Remote::class))
    check(Reflekt.annotatedWith(Registered::class).toSet() == setOf(Local::class, shared.Remote::class))
    check(Reflekt.annotatedWith(Marker::class).single() == Marked::class)
    val type: KClass<*> = User::class
    check(type.staticFunctions.isEmpty() && type.staticProperties.isEmpty())
    check(type.createType(nullable = true) == typeOf<User?>())
    check(Box::class.createType(listOf(KTypeProjection.STAR)) == typeOf<Box<*>>())
    check(Box::class.typeParameters.single().name == "T")
    val parameter = Ordered::class.typeParameters.single()
    check(parameter.upperBounds.single().arguments.single().type!!.classifier == parameter)
    check(Middle::class.supertypes.single { it.classifier == Box::class }.arguments.single().type!!.arguments.single().type!!.classifier ==
        Middle::class.typeParameters.single())
}

class Ordered<T : Comparable<T>>
