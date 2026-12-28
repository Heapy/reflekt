package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.full.declaredMemberExtensionFunctions
import kotlin.reflect.full.declaredMemberExtensionProperties
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties

private fun names(items: Collection<KCallable<*>>) = items.map { it.name }.sorted()

fun main() {
    val records = listOf(
        names(Record::class.members),
        names(Record::class.declaredMemberProperties),
        names(Record::class.declaredMemberExtensionProperties),
        names(Record::class.declaredMemberFunctions),
    )
    val commands = listOf(
        names(Handler::class.members),
        names(Handler::class.declaredMemberProperties),
        names(Handler::class.declaredMemberFunctions),
        names(Handler::class.declaredMemberExtensionFunctions),
    )
    val plain = names(Plain::class.members)
    val parameters = Plain::class.typeParameters.size
    println("indexed.records|$records|$commands|$plain|$parameters")
}
