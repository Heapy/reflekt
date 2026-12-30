package boundary

import java.util.TimeZone
import kotlin.reflect.KClass
import kotlin.reflect.KType

open class Zones {
    fun names() = TimeZone.getAvailableIDs()
    fun label() = TimeZone.getDefault().id
    fun explicit(): Array<String> = TimeZone.getAvailableIDs()
}

class Timetable : Zones()

private fun KType.marks(): String {
    val marker = if (this.isMarkedNullable) "nullable" else "plain"
    return marker + this.arguments.joinToString("") { ":" + it.variance + ":" + it.type?.marks() }
}

private fun inspect(owner: KClass<*>): String {
    val methods = owner.members.associateBy { it.name }
    return listOf("label", "names", "explicit").joinToString(",") { methods.getValue(it).returnType.marks() }
}

fun main() {
    println("zones|" + inspect(Zones::class) + "|" + inspect(Timetable::class))
}
