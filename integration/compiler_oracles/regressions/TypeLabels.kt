package boundary

import kotlin.reflect.KType
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.hasAnnotation

@Target(AnnotationTarget.TYPE)
@Retention(AnnotationRetention.RUNTIME)
annotation class Label(val value: String)

interface Parcel<T>
class Shipment(val id: @Label("id") String) : Parcel<@Label("parent") String> {
    fun send(input: @Label("input") String): @Label("result") String = input
    fun route(): List<@Label("line") String?> = listOf(id)
    fun plain(): String = id
}

private fun KType.read(): String {
    val label = this.findAnnotation<Label>()?.value
    return "$label:${this.hasAnnotation<Label>()}"
}

fun main() {
    val owner = Shipment::class
    val entries = owner.members.associateBy { it.name }
    val send = entries.getValue("send")
    println(listOf(
        owner.constructors.single().parameters.single().type.read(),
        entries.getValue("id").returnType.read(),
        send.parameters.last().type.read(),
        send.returnType.read(),
        entries.getValue("route").returnType.arguments.single().type!!.read(),
        owner.supertypes.single { it.classifier == Parcel::class }.arguments.single().type!!.read(),
        entries.getValue("plain").returnType.read(),
    ))
}
