package demo

import demo.publication.verifyPublication
import kotlin.reflect.full.*
import io.heapy.reflekt.Reflekt

fun staticReflection(): Boolean {
    verifyPublication()
    verifyFactoryBoundary()
    verifyPairs(PairBoundary::class)
    verifyTriples(TripleBoundary::class)
    val factory = Reflekt.constructor<User, (String, Int) -> User>()
    return Empty::class.createInstance().message == "ok" && Reflekt.createInstance<Empty>().message == "ok" &&
        User::class.isData && !User::class.isSealed && Local::class.objectInstance === Local &&
        factory("Fast", 7) == User("Fast", 7)
}

fun indexedObjects() = Reflekt.objects().withSuperType<shared.Handler>().toList()
    .map { it.objectInstance.handle() }.sorted()

fun main() {
    rejectedCalls(ReifiedProperty::class, full = false)
    inheritedFailures(full = false)
    check(runCatching { Class.forName("kotlin.reflect.jvm.internal.KClassImpl") }.isFailure)
    check("demo.Aa".hashCode() == "demo.BB".hashCode())
    check(Reflekt.findClass("demo.BB") == BB::class)
    check(Reflekt.findClass("demo.Aa") == Aa::class)
    check(Reflekt.findClass("demo.Change.Insert") == Change.Insert::class)
    check(Reflekt.findClass("demo.Unknown") == null)
    check(staticReflection())
    staticMembers()
    repeatedLookup(PublicApi::class, SecretApi::class)
    indexedReflection()
    discovery()
    hierarchy()
    moreMembers()
    attributes()
    typeInformation()
    check(io.heapy.reflekt.SmartReflekt.classes<Any>().filter { it.isData }.resolve().any { it.kClass == User::class })
    check(indexedObjects() == listOf("local", "remote"))
    check(Reflekt.classes().withSuperType<shared.Handler>().toList().single().kClass == Echo::class)
    val handlers = Reflekt.classes().withSuperType<shared.Handler>().constructors<(String) -> shared.Handler>()
    check(handlers.single()("yes").handle() == "yes")
    val functions = Reflekt.functions().withAnnotations<(String) -> String>(shared.Registered::class).toList()
    check(functions.map { it("x") }.toSet() == setOf("[x]", "X"))
    println("Static reflection OK")
}

fun staticMembers() {
    val user = User("May", 4)
    check(Reflekt.properties<User>().single { it.name == "name" }.get(user) == "May")
    val age = User::class.memberProperties.single { it.name == "age" } as kotlin.reflect.KMutableProperty1<User, Int>
    age.set(user, 8)
    check(age.get(user) == 8)
    val greet = User::class.declaredMemberFunctions.single { it.name == "hello" } as (User, String) -> String
    check(greet(user, "hello") == "hello May")
    val ctor = User::class.primaryConstructor as (String, Int) -> User
    check(ctor("May", 8) == user)
    val another = User::class.constructors.single() as (String, Int) -> User
    check(another("May", 8) == user)
}

sealed interface Change {
    data class Insert(val value: Int) : Change
    object Delete : Change
    companion object
}

fun hierarchy() {
    check(Change::class.sealedSubclasses.toSet() == setOf(Change.Insert::class, Change.Delete::class))
    check(Change::class.nestedClasses.toSet() == setOf(Change.Insert::class, Change.Delete::class, Change.Companion::class))
    check(Change::class.companionObject == Change.Companion::class)
    check(Change::class.companionObjectInstance === Change.Companion)
    check(Reflekt.classOf<User>().simpleName == "User")
    check(Reflekt.classOf<User>().qualifiedName == "demo.User")
    check(Reflekt.classOf<User>().isData)
    check(Change.Delete::class.qualifiedName == "demo.Change.Delete")
}

class Extensions {
    fun String.appendBang() = "$this!"
    val String.doubled get() = this + this
}

fun moreMembers() {
    val value: Any = User("May")
    check(User::class.isInstance(value))
    check(User::class.safeCast(value)?.age == 42)
    check(User::class.safeCast(1) == null)
    check(Change.Insert::class.isSubclassOf(Change::class))
    check(Change::class.isSuperclassOf(Change.Delete::class))
    check(User::class.members.any { it.name == "name" })
    check(User::class.declaredMembers.any { it.name == "hello" })
    val extensions = Extensions()
    val double = Extensions::class.memberExtensionProperties.single() as kotlin.reflect.KProperty2<Extensions, String, String>
    check(double.get(extensions, "a") == "aa")
    val bang = Extensions::class.declaredMemberExtensionFunctions.single() as (Extensions, String) -> String
    check(bang(extensions, "a") == "a!")
}

@Retention(AnnotationRetention.BINARY)
annotation class Marker
annotation class Info(val value: String, val level: Int = 2)
@Marker @Info("test") class Marked

fun attributes() {
    check(Marked::class.visibility == kotlin.reflect.KVisibility.PUBLIC)
    check(Marked::class.annotations.single() == Info("test"))
    check(Reflekt.classes().withAnnotations<Any>(Marker::class).toList().single().kClass == Marked::class)
    check(Change.Insert::class.superclasses.contains(Change::class))
    check(Change.Insert::class.allSuperclasses.contains(Any::class))
}

interface Box<T>
open class Middle<T> : Box<List<T>>
class Specific : Middle<String>()

fun typeInformation() {
    val value: Any = User("May")
    check(User::class.cast(value) === value)
    check(runCatching { User::class.cast(null) }.exceptionOrNull() is TypeCastException)
    check(User::class.typeParameters.isEmpty())
    check(Specific::class.supertypes.single() == kotlin.reflect.typeOf<Middle<String>>())
    check(kotlin.reflect.typeOf<Box<List<String>>>() in Specific::class.allSupertypes)
    check(Box::class.starProjectedType == kotlin.reflect.typeOf<Box<*>>())
}
