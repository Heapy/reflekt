package boundary

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.ClassOperation.*
import io.heapy.reflekt.resolution.indexedFunction
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.selection.Unavailable
import kotlin.reflect.*
import kotlin.reflect.full.*

private fun names(items: Collection<*>?) =
    items?.map { (it as KCallable<*>).name }?.sorted()?.toString() ?: "-"

private fun reference(type: KClass<*>, owners: List<KClass<*>>): String {
    // A reified function needs its type argument at the call site. A member extension needs another receiver.
    // The Java intermediary cannot publish its Kotlin parent's internal declarations to this client.
    fun usable(items: Collection<KCallable<*>>) = items.none { item ->
        item.visibility == KVisibility.INTERNAL || item.typeParameters.any { it.isReified } ||
            (item is KProperty<*> && item.extensionReceiverParameter != null)
    }
    val commands = type.memberFunctions.takeIf(::usable)
    val fields = type.memberProperties.takeIf { usable(it) && usable(type.memberExtensionProperties) }
    val localCommands = type.declaredMemberFunctions.takeIf(::usable)
    val localFields = type.declaredMemberProperties.takeIf { usable(it) && usable(type.declaredMemberExtensionProperties) }
    val localParents = type.allSuperclasses.all { it == Any::class || it in owners }
    val cached = type.members.takeIf { localParents && usable(it) }
    return listOf(cached, commands, fields, localCommands, localFields).joinToString("/", transform = ::names)
}

private fun indexed(type: KClass<*>): String {
    val provider = indexedEntry(type) ?: return "absent"
    fun select(operation: ClassOperation): Collection<*>? {
        val result = provider.resolve(operation)
        return if (result === Unavailable) null else result as Collection<*>
    }
    val cached = if (provider.details.stableMembers) select(MEMBERS) else null
    return listOf(cached, select(MEMBER_FUNCTIONS), select(MEMBER_PROPERTIES),
        select(DECLARED_MEMBER_FUNCTIONS), select(DECLARED_MEMBER_PROPERTIES)).joinToString("/", transform = ::names)
}

private fun constructors(type: KClass<*>, oracle: Boolean): String {
    fun shape(fn: KFunction<*>): String {
        val view = if (oracle) fn else indexedFunction(fn)
        return view.parameters.joinToString(",", "(", ")") { it.name ?: "_" }
    }
    fun primary(fn: KFunction<*>?) = fn?.let(::shape) ?: "none"
    if (oracle) return "${primary(type.primaryConstructor)}/${type.constructors.map(::shape).sorted()}"
    val provider = indexedEntry(type) ?: return "absent"
    val metadata = provider.constructorDetails
    val first = if (metadata.knowsPrimary) primary(metadata.primaryConstructor) else "?"
    val all = if (metadata.knowsConstructors) {
        (provider.resolve(CONSTRUCTORS) as Collection<*>).map { shape(it as KFunction<*>) }.sorted()
    } else "?"
    return "$first/$all"
}

fun main(args: Array<String>) {
    val owners = listOf(Menu::class, Counter::class, Register::class, Caption::class,
        Title::class, Filters::class, Search::class) + controls()
    val oracle = args.single() == "oracle"
    val rows = owners.map { if (oracle) reference(it, owners) else indexed(it) }
    val factories = listOf(Menu::class, Shortcut::class, ActionGroup::class).map { constructors(it, oracle) }
    println("menu|" + (rows + factories).joinToString("|"))
}
