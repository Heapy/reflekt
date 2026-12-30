package boundary

import kotlin.reflect.KClass
import kotlin.reflect.full.companionObject
import kotlin.reflect.full.companionObjectInstance

private val events = mutableListOf<String>()

enum class Region { WEST; init { events += "west" } }
enum class Cache { LOCAL; init { events += "local" } }
enum class Policy { LATE; init { events += "late" } }
enum class Privacy { HIDDEN; init { events += "hidden" } }
enum class Storage { DISK; init { events += "disk" } }

annotation class Route(val region: Region = Region.WEST)
annotation class Cached(val cache: Cache)
annotation class Load(val policy: Policy)
annotation class Private(val privacy: Privacy)
annotation class Store(val storage: Storage)

@Route open class Origin
@Cached(Cache.LOCAL) open class DefaultStore
@Private(Privacy.HIDDEN) open class Secret
@Store(Storage.DISK) open class Disk

class Registry {
    private class Zone : Origin()
    companion object Main : DefaultStore()
    @Load(Policy.LATE) class Archive
}

class FileStore {
    private class Key : Secret()
    class Data : Disk()
}

private fun provider(type: KClass<*>) = type.companionObject?.simpleName
private fun instance(type: KClass<*>) = type.companionObjectInstance

fun main() {
    val cold = Registry::class.simpleName
    val before = events.toList()
    val name = provider(Registry::class)
    val selected = events.toList()
    val same = instance(Registry::class) === Registry.Main
    val repeat = events.toList()
    val archive = Registry.Archive::class.isFinal
    val after = events.toList()
    val absent = provider(FileStore::class)
    println("stores|$cold:$before|$name:$selected|$same:$repeat|$archive:$after|$absent:$events")
}
