package demo

import kotlin.reflect.*
import kotlin.reflect.full.*
import io.heapy.reflekt.*
import shared.Registered

annotation class Route
@Route annotation class Get
annotation class Inject

@Registered
class Endpoint {
    @Inject var user: User = User("initial")
    @Get fun greet(name: String): String = "Hi $name"
    suspend fun handle() = "ok"
}

fun <T : CharSequence> identity(value: T) = value
suspend fun request(path: String = "/") = path

context(name: String, prefix: String)
fun welcome(suffix: String = "!") = prefix + name + suffix

@OptIn(ExperimentalContextParameters::class)
internal fun contextualWelcome() {
    val welcome = Reflekt.topLevelFunctions().single { it.name == "welcome" }
    val ctx = welcome.contextParameters
    check(ctx.map { it.name } == listOf("name", "prefix"))
    check(welcome.callBy(mapOf(ctx[1] to "Hello ", ctx[0] to "Ada")) == "Hello Ada!")
    val missing = runCatching { welcome.callBy(mapOf(ctx[0] to "Ada")) }.exceptionOrNull()
    check(missing is IllegalArgumentException)
}

private fun emptySupertypeQueries() {
    val classes = Reflekt.classes().withSuperTypes()
    val objects = Reflekt.objects().withSuperTypes()
    check(classes.toList().isEmpty() && objects.toList().isEmpty())
    check(Reflekt.classes().withSuperType<User>().toList().isNotEmpty())
    check(Reflekt.objects().withSuperType<Local>().toList().isNotEmpty())
    val matches = listOf(
        classes.withSuperType<User>().toList(),
        classes.withAnnotations<Endpoint>(Registered::class).toSet(),
        objects.withSuperType<Local>().toList(),
        objects.withAnnotations<Local>(Registered::class).toSet(),
    )
    check(matches.all { it.isEmpty() }) { "Refining an empty supertype query produced $matches" }
}

fun discovery() {
    emptySupertypeQueries()
    contextualWelcome()
    val endpoints = Reflekt.classes().withSuperType<Any>().withAnnotations(Registered::class)
        .inPackage("demo").filter { !it.isAbstract }.toList()
    check(endpoints.single().kClass == Endpoint::class)
    val greet = Reflekt.methods().withAnnotation<Get>().returning<String>().withParameters(typeOf<String>()).toList().single()
    check(greet.call(Endpoint(), "Ada") == "Hi Ada")
    check(Reflekt.methods().withMetaAnnotation<Route>().inPackage("demo").toList().single() == greet)
    check(Reflekt.methods().declaredIn(Endpoint::class).suspending().toList().single().name == "handle")
    check(Reflekt.properties().withAnnotation<Inject>().ofType<User>().mutable().toList().single().name == "user")
    val identity = Reflekt.topLevelFunctions().single { it.name == "identity" }
    check(identity.typeParameters.single().upperBounds.single().classifier == CharSequence::class)
    check(identity.call("ok") == "ok")
    check(Reflekt.topLevelFunctions().single { it.name == "request" }.isSuspend)
}
