package boundary

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.ClassOperation.*
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.selection.Unavailable
import kotlin.reflect.*
import kotlin.reflect.full.*

private fun names(items: Collection<*>?) =
    items?.map { (it as KCallable<*>).name }?.sorted()?.toString() ?: "-"

private fun reference(type: KClass<*>): String {
    // A reified function needs its type argument at the call site. A member extension needs another receiver.
    fun usable(items: Collection<KCallable<*>>) = items.none { item ->
        item.typeParameters.any { it.isReified } ||
            (item is KProperty<*> && item.extensionReceiverParameter != null)
    }
    val commands = type.memberFunctions.takeIf(::usable)
    val fields = type.memberProperties.takeIf { usable(type.memberExtensionProperties) }
    val localCommands = type.declaredMemberFunctions.takeIf(::usable)
    val localFields = type.declaredMemberProperties.takeIf { usable(type.declaredMemberExtensionProperties) }
    val cached = type.members.takeIf(::usable)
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

fun main(args: Array<String>) {
    val owners = listOf(Menu::class, Counter::class, Register::class, Caption::class,
        Title::class, Filters::class, Search::class)
    val rows = owners.map { if (args.single() == "oracle") reference(it) else indexed(it) }
    println("menu|" + rows.joinToString("|"))
}
