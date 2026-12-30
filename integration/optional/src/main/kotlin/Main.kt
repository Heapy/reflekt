package optional

import io.heapy.reflekt.Reflekt
import kotlin.reflect.KParameter

fun main() {
    check(runCatching { Class.forName("foreign.Base") }.exceptionOrNull() is ClassNotFoundException)
    check(Reflekt.findClass("optional.GoodBefore") == GoodBefore::class)
    check(Reflekt.findClass("optional.Unavailable") == null)
    check(Reflekt.findClass("optional.GoodAfter") == GoodAfter::class)
    check(Reflekt.objects().withSuperType<Any>().toList().single().objectInstance === GoodAfter)
    check(Reflekt.types().toSet() == setOf(GoodBefore::class, GoodAfter::class))
    check(Reflekt.topLevelFunctions().any { it.name == "available" })
    check(Reflekt.functions().withAnnotations<(String) -> String>().toList().single()("ok") == "available ok")
    val methods = Reflekt.methods().declaredIn(GoodBefore::class)
    check(methods.named("plain").toList().single().name == "plain")
    check(methods.withAnnotation<Deprecated>().toList().single().name == "kotlinMarker")
    val value = GoodBefore()
    val plus = GoodBefore::class.members.single { it.name == "plus" }
    val key = plus.parameters.first()
    check(key.kind == KParameter.Kind.INSTANCE && plus.parameters.last().isOptional)
    check(value.plain() == 42)
    missingCaller { plus.call(value, 3) }
    missingCaller { plus.callBy(mapOf(key to value)) }
    println("Optional dependency isolation OK")
}

private inline fun missingCaller(call: () -> Any?) {
    val failure = runCatching(call).exceptionOrNull()
    check(failure is NoClassDefFoundError && failure.cause is ClassNotFoundException) { "Unexpected caller failure $failure" }
}
