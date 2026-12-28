package query

import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.callByName
import kotlin.jvm.internal.CallableReference
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.KCallable

private fun owner(ref: KCallable<*>) =
    ((ref as CallableReference).owner as ClassBasedDeclarationContainer).jClass.name

fun main() {
    val lane = System.getProperty("lane", "ic")
    val indexed = Reflekt.topLevelFunctions().single()
    val key = ::answer
    val returned = answerRef()
    val ignored = ignoredRef()
    check(indexed.name == "answer" && owner(indexed) == "query.Bundle")
    check(owner(ignored) == "query.Bundle__LeftKt")
    check(runCatching { ignored.callByName(emptyMap()) }.exceptionOrNull() is KotlinReflectionNotSupportedError)
    check(runCatching { key.call(2) }.exceptionOrNull() is KotlinReflectionNotSupportedError)
    check(runCatching { ::label.call() }.exceptionOrNull() is KotlinReflectionNotSupportedError)
    val result = listOf(indexed.callByName(emptyMap()), key.callByName(emptyMap()),
        returned.callByName(mapOf("value" to 13)))
    check(indexed == key && indexed == returned && foreign.function() == key)
    check(::label == labelRef() && ::label == foreign.property())
    println("state $lane $result")
}
