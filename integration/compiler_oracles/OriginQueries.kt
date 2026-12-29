package boundary

import external.Library
import external.Marker
import kotlin.reflect.KProperty1
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.memberProperties
import specimen.Sample

class Local(val code: Int)
class Joined(val label: String) : Library(), Marker

private fun <T : Any> rows(instance: T, properties: Collection<KProperty1<T, *>>) =
    properties.map { it.name + "=" + it.get(instance) }.sorted()

fun main() {
    val local = rows(Local(7), Local::class.memberProperties)
    val neighbor = rows(Sample(13), Sample::class.memberProperties)
    val inherited = rows(Joined("test"), Joined::class.memberProperties)
    val declared = rows(Joined("self"), Joined::class.declaredMemberProperties)
    val binary = rows(Library(), Library::class.memberProperties)
    println("source.members|$local|$neighbor|$inherited|$declared|$binary")
}
