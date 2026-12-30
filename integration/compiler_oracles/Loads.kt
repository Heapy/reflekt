package boundary

import kotlin.reflect.KClass
import kotlin.reflect.KMutableProperty

private val events = mutableListOf<String>()

interface Stock<T> {
    var item: T
    var current: T
        get() = item.also { events += "read$it" }
        set(value) {
            events += "write$value"
            item = value
        }
}

open class Warehouse(override var item: Int) : Stock<Int>
class LoadingBay : Warehouse(0)
class Vendor<T>(override var item: T) : Stock<T>

private fun sample(owner: KClass<*>): String {
    val property = owner.members.singleOrNull { it.name == "current" } as? KMutableProperty<*> ?: return "missing"
    val read = property.getter
    val write = property.setter
    val (target, amount) = write.parameters
    val local = Warehouse(1)
    val remote = Vendor(3)
    write.callBy(mapOf(amount to 2, target to local))
    val updated = read.call(local)
    val offered = try {
        write.call(remote, 4)
        "written"
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    val observed = try {
        read.callBy(mapOf(read.parameters.single() to remote))
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    return "$updated:$offered:$observed:${remote.item}"
}

fun main() {
    val values = listOf(sample(Warehouse::class), sample(LoadingBay::class))
    println("stock|$values|$events")
}
