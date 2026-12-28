package boundary

import kotlin.reflect.*
import kotlin.reflect.full.*

enum class Phase { COLD, WARM }

@Target(AnnotationTarget.CLASS, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER,
    AnnotationTarget.VALUE_PARAMETER)
annotation class Marker(val name: String, val phase: Phase = Phase.WARM)

open class Parent<V> {
    @Marker("parent")
    open fun lookup(@Marker("index") position: Int = 0): V? = null
}

@Marker("record", Phase.COLD)
class Record<T : CharSequence> @Marker("new") constructor(
    @param:Marker("read") @property:Marker("id") val key: T,
    @Marker("data") values: List<T?> = emptyList(),
) : Parent<T>() {
    @get:Marker("get") @set:Marker("set") @setparam:Marker("update")
    var label: String? = values.firstOrNull()?.toString()

    @Marker("batch")
    fun <R : Number> String.batch(@Marker("count") count: R, vararg rest: Long): Pair<String, R?> = repeat(rest.size + 1) to count

    context(@Marker("context") base: Int)
    operator fun plus(@Marker("rhs") value: Int): Int = value + base
}

private fun List<Annotation>.markers() = filterIsInstance<Marker>()
    .joinToString("") { "@${it.name}:${it.phase}" }

private fun KType.token(): String {
    val type = classifier
    val name = if (type is KClass<*>) type.simpleName else (type as KTypeParameter).name
    val args = if (arguments.isEmpty()) "" else arguments.joinToString(",", "<", ">") { part ->
        val prefix = when (part.variance) {
            KVariance.OUT -> "out "
            KVariance.IN -> "in "
            else -> ""
        }
        prefix + (part.type?.token() ?: "*")
    }
    return name + args + if (isMarkedNullable) "?" else ""
}

private fun List<KTypeParameter>.bounds() = if (isEmpty()) "" else joinToString(",", "<", ">") {
    "${it.name}:${it.variance}:${it.upperBounds.map(KType::token)}"
}

private fun KParameter.slot() = "${index}:${kind}:${name}:${type.token()}" +
    (if (isOptional) "=" else "") + (if (isVararg) "..." else "") + annotations.markers()

private fun KCallable<*>.signature(): String {
    val flags = listOfNotNull(
        visibility, "final".takeIf { isFinal }, "open".takeIf { isOpen }, "abstract".takeIf { isAbstract },
        "suspend".takeIf { isSuspend }, "operator".takeIf { this is KFunction<*> && isOperator },
    ).joinToString("/")
    return "${name}${typeParameters.bounds()}${parameters.map { it.slot() }}:${returnType.token()}:$flags${annotations.markers()}"
}

private fun Collection<KCallable<*>>.rows() = flatMap { item ->
    listOfNotNull(item, (item as? KProperty<*>)?.getter, (item as? KMutableProperty<*>)?.setter)
}.map { it.signature() }.sorted()

private fun inspect(type: KClass<*>, phase: KClass<*>) {
    val fields = listOf(
        "type=${type.simpleName}${type.typeParameters.bounds()}${type.annotations.markers()}",
        "bases=${type.supertypes.map { it.token() }}",
        "primary=${type.primaryConstructor?.signature()}",
        "constructors=${type.constructors.rows()}",
        "members=${type.members.rows()}",
        "declared=${type.declaredMembers.map { it.name }.sorted()}",
        "staticFunctions=${phase.staticFunctions.rows()}",
        "staticProperties=${phase.staticProperties.rows()}",
    )
    println("member.contract|" + fields.joinToString("|"))
}

fun main() = inspect(Record::class, Phase::class)
