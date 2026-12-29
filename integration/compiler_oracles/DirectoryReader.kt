package boundary

import io.heapy.reflekt.Reflekt
import kotlin.reflect.*
import kotlin.reflect.full.declaredMembers

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val append: KFunction2<Directory, String, String> = Directory::append
    fun compare(owner: KClass<*>, vararg keys: KCallable<*>): String {
        val members = if (oracle) owner.declaredMembers else
            Reflekt.methods().declaredIn(owner).toList() + Reflekt.properties().declaredIn(owner).toList()
        val names = keys.map { it.name }
        val candidates = members.filter { it.name in names }
        val lookup = candidates.associateWith { it.name }
        val missing = keys.filter { key ->
            lookup[key] != key.name || candidates.none {
                it == key && key == it && it.hashCode() == key.hashCode()
            }
        }
        return "${candidates.size}/${lookup.size}/" + missing.map { it.name }.sorted()
    }
    val directory = compare(Directory::class, Directory::id, resolver, Directory::active, Directory::name,
        Directory::label, Directory::revision, append)
    val column = compare(Column::class, Column<String>::text, Column<String>::update)
    val number = compare(NumberKey::class, NumberKey::raw, NumberKey::text)
    val record = compare(Label::class, Label::value)
    val entry = compare(Entry::class, Entry::identify)
    println("catalog.keys|$directory|$column|$number|$record|$entry")
}
