package optional

import io.heapy.reflekt.Reflekt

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
    println("Optional dependency isolation OK")
}
