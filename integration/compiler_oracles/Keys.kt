package boundary

import kotlin.reflect.KCallable
import kotlin.reflect.KClass
import kotlin.reflect.KFunction2
import kotlin.reflect.full.declaredMembers
import kotlin.reflect.full.declaredMemberProperties

@JvmRecord
data class Key(val text: String)

class Registry(val label: String) {
    var enabled = true
    val isReady get() = enabled
    val deferred by lazy { label }
    @get:JvmName("renamedGetter") val alias get() = label

    fun text(value: String?) = value
    fun key(value: Any?) = value
    fun self(value: Registry) = value
    fun <T> copy(value: T) = value
    fun <T : CharSequence> bounded(value: T) = value
    @JvmName("writeTag") fun tag(value: String) = value
    fun active(value: Boolean) = value
    fun byte(value: Byte) = value
    fun char(value: Char) = value
    fun short(value: Short) = value
    fun int(value: Int) = value
    fun long(value: Long) = value
    fun float(value: Float) = value
    fun double(value: Double) = value
    fun count(value: Int?) = value
    fun clear() { enabled = false }
    fun list(value: List<String>?) = value
    fun elements(value: MutableCollection<String>) = value
    fun group(value: Set<String>) = value
    fun index(value: MutableMap<String, Int>) = value
    fun keys(value: Iterator<String>) = value
    fun entries(value: MutableListIterator<String>) = value
}

private fun read(owner: KClass<*>, record: KClass<*>): List<KCallable<*>> =
    owner.declaredMembers + owner.constructors + record.declaredMemberProperties

fun main() {
    val copy: KFunction2<Registry, String, String> = Registry::copy
    val bounded: KFunction2<Registry, String, String> = Registry::bounded
    val direct = listOf<KCallable<*>>(
        ::Registry, Registry::label, Registry::enabled, Registry::isReady, Registry::deferred, Registry::alias,
        Registry::text, Registry::key, Registry::self, copy, bounded, Registry::tag, Registry::active,
        Registry::byte, Registry::char, Registry::short, Registry::int, Registry::long, Registry::float,
        Registry::double, Registry::count, Registry::clear, Registry::list, Registry::elements, Registry::group,
        Registry::index, Registry::keys, Registry::entries, Key::text,
    )
    val indexed = read(Registry::class, Key::class)
    val ids = direct.withIndex().associate { it.value to it.index }
    val missing = indexed.filterNot { it in ids }.map { it.name }.sorted()
    val unpaired = direct.filter { original ->
        indexed.none { it == original && original == it && it.hashCode() == original.hashCode() }
    }.map { it.name }.sorted()
    println("registry.keys|${direct.size}|${ids.size}|${indexed.size}|$missing|$unpaired")
}
