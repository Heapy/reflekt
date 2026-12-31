package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.full.declaredMemberExtensionProperties
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties

open class Desk(val code: Int) {
    private val String.owner get() = this + code
    fun check() = code
}

class Branch : Desk(1)

open class Folder(val title: String) {
    private inline fun <reified T> kind() = T::class
    fun count() = title.length
}

class Drawer : Folder("drawer")
class Box<T>(val item: T) {
    fun open() = item
}

private fun names(items: Collection<KCallable<*>>) = items.map { it.name }.sorted().toString()

fun main() {
    val rows = listOf(
        names(Desk::class.members), names(Desk::class.declaredMemberFunctions),
        names(Desk::class.declaredMemberProperties), names(Desk::class.declaredMemberExtensionProperties),
        names(Branch::class.members), names(Branch::class.memberProperties),
        names(Folder::class.members), names(Folder::class.declaredMemberFunctions),
        names(Folder::class.declaredMemberProperties), names(Drawer::class.memberFunctions),
        names(Drawer::class.memberProperties), names(Box::class.members),
    )
    println("shelves|" + rows.joinToString(";"))
}
