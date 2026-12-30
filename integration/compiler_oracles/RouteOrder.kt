package boundary

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.ClassOperation.*
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.selection.Unavailable
import kotlin.reflect.*
import kotlin.reflect.full.*

// Saved route numbers are positions in this runtime's Full listing.
private fun layout(type: KClass<*>, oracle: Boolean): String {
    val provider = if (oracle) null else indexedEntry(type) ?: return "absent"
    fun verify(operation: ClassOperation, reference: Collection<KCallable<*>>): String {
        fun key(call: KCallable<*>, view: KCallable<*>): String {
            val kind = when (call) {
                is KMutableProperty<*> -> "var"
                is KProperty<*> -> "val"
                else -> "fun"
            }
            val args = view.parameters.filter { it.kind != KParameter.Kind.INSTANCE }.map { param ->
                val t = (param.type.classifier as KClass<*>).simpleName
                "${param.kind}:$t:${param.type.isMarkedNullable}:${param.isOptional}"
            }
            val result = view.returnType
            val typeName = (result.classifier as KClass<*>).simpleName
            return "$kind:${call.name}:$args:$typeName:${result.isMarkedNullable}:${view.isSuspend}"
        }
        val table = provider?.resolve(operation)
        if (table === Unavailable) return "-"
        val routeIds = reference.map { key(it, it) }
        val current = if (oracle) routeIds else (table as Collection<*>).map {
            val item = it as KCallable<*>
            key(item, indexedCallable(item))
        }
        return "${current.size}:${current.sorted() == routeIds.sorted()}:${current == routeIds}"
    }
    return listOf(
        verify(MEMBERS, type.members),
        verify(DECLARED_MEMBERS, type.declaredMembers),
        verify(MEMBER_FUNCTIONS, type.memberFunctions),
        verify(MEMBER_PROPERTIES, type.memberProperties),
    ).joinToString("/")
}

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    println("routing|" + listOf(Base::class, Screen::class).joinToString("|") { layout(it, oracle) })
}
